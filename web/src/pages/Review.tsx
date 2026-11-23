import { useEffect, useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import type { Grade, QuestionDetail, ReviewSessionData } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { useGrade, useGradePreview, useReviewSession, useStopwatch } from '../lib/hooks';
import { GRADES, topicName } from '../lib/labels';
import { GradeButtonRow } from '../components/QuestionAnswer';
import { InlineText } from '../components/InlineText';
import { MarkdownInline } from '../components/Markdown';
import { Button, EmptyState, ErrorState, LevelBadge, LinkButton, ProgressBar, Skeleton, cx } from '../components/ui';
import { IconCheck } from '../components/icons';

export default function Review() {
  const { user } = useAuth();
  const [sp] = useSearchParams();
  const topic = sp.get('topic') ?? undefined;
  if (!user) {
    return <EmptyState title="Đăng nhập để bắt đầu ôn tập" hint="Lịch ôn được tính riêng cho từng tài khoản."
      action={<LinkButton to="/login" variant="primary">Đăng nhập</LinkButton>} />;
  }
  return <Session key={topic ?? 'all'} topic={topic} />;
}

function Session({ topic }: { topic?: string }) {
  const session = useReviewSession(topic);
  if (session.isLoading) return <div className="mx-auto flex w-full max-w-[640px] flex-col gap-6"><Skeleton className="h-6 w-full" /><Skeleton className="h-80 w-full rounded-2xl" /><Skeleton className="h-24 w-full" /></div>;
  if (session.isError) return <ErrorState error={session.error} onRetry={() => session.refetch()} />;
  const d = session.data;
  if (!d) return null;
  if (!d.id || d.cards.length === 0) {
    return <EmptyState title="Không có thẻ nào cần ôn" hint="Bạn đã ôn hết thẻ đến hạn. Quay lại sau, hoặc học thêm câu hỏi mới."
      action={<LinkButton to="/questions" variant="primary">Xem bộ câu hỏi</LinkButton>} />;
  }
  return <Flashcards d={d} sessionId={d.id} onRestart={() => session.refetch()} />;
}

/** Số phút còn lại ước tính theo thời gian trả lời gợi ý của các thẻ chưa ôn. */
export function minutesLeft(questions: Pick<QuestionDetail, 'estimatedSeconds'>[]): number {
  return Math.max(1, Math.ceil(questions.reduce((s, q) => s + q.estimatedSeconds, 0) / 60));
}

function Flashcards({ d, sessionId, onRestart }: { d: ReviewSessionData; sessionId: string; onRestart: () => void }) {
  const grade = useGrade();
  const [pos, setPos] = useState(0);
  const [flipped, setFlipped] = useState(false);
  const [tally, setTally] = useState<Record<Grade, number>>({ FORGOT: d.forgot, HARD: d.hard, GOOD: d.good, EASY: d.easy });
  const submitting = useRef(false);
  const cards = d.cards;
  const card = cards[pos];
  const q = card?.question;
  const preview = useGradePreview(q?.id ?? '');
  const elapsed = useStopwatch(q?.id);

  useEffect(() => { setFlipped(false); }, [pos]);

  // Space / Enter: lật thẻ (không bắt khi đang focus ô nhập hoặc nút/liên kết để nút tự xử lý).
  useEffect(() => {
    const on = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      if (t && (['INPUT', 'TEXTAREA', 'SELECT', 'BUTTON', 'A'].includes(t.tagName) || t.isContentEditable)) return;
      if (e.metaKey || e.ctrlKey || e.altKey) return;
      if (e.key === ' ' || e.key === 'Enter') { e.preventDefault(); setFlipped((f) => !f); }
    };
    window.addEventListener('keydown', on);
    return () => window.removeEventListener('keydown', on);
  }, []);

  if (pos >= cards.length) {
    const total = d.answered + cards.length;
    return (
      <div className="mx-auto flex w-full max-w-[640px] flex-col items-center gap-5 rounded-2xl border border-solid border-neutral-border bg-surface-card px-10 py-10 text-center shadow-md">
        <div className="grid h-12 w-12 place-items-center rounded-full bg-success-100 text-success-600"><IconCheck size={26} /></div>
        <h1 className="text-header text-default-font">Hoàn thành {total} thẻ</h1>
        <div className="grid w-full grid-cols-4 gap-2">
          {GRADES.map((g) => <div key={g.grade} className="rounded-lg bg-subtle-background p-3">
            <div className="text-header text-default-font">{tally[g.grade]}</div><div className="text-caption text-tertiary-font">{g.label}</div></div>)}
        </div>
        <div className="flex flex-wrap justify-center gap-2">
          <Button variant="primary" onClick={onRestart}>Ôn thêm</Button>
          <LinkButton to="/progress">Xem tiến độ</LinkButton>
        </div>
      </div>
    );
  }

  const onGrade = (g: Grade) => {
    if (submitting.current) return;
    submitting.current = true;
    grade.mutate({ id: q.id, grade: g, seconds: elapsed(), sessionId }, {
      onSuccess: () => { setTally((t) => ({ ...t, [g]: t[g] + 1 })); setPos((p) => p + 1); },
      onSettled: () => { submitting.current = false; },
    });
  };

  const current = d.answered + pos + 1;
  const total = d.answered + cards.length;
  const left = minutesLeft(cards.slice(pos).map((c) => c.question));
  return (
    <div className="mx-auto flex w-full flex-col items-center gap-6">
      <div className="flex w-full max-w-[640px] items-center gap-4">
        <span className="whitespace-nowrap text-body-bold text-default-font">{current} / {total}</span>
        <div className="flex grow shrink-0 basis-0 items-start"><ProgressBar value={current} max={total} label="Tiến độ phiên ôn" /></div>
        <span className="whitespace-nowrap text-caption text-subtext-color">~{left} phút còn lại</span>
      </div>

      <div role="button" tabIndex={0} aria-label={flipped ? 'Lật lại thẻ' : 'Lật thẻ'} onClick={() => setFlipped((f) => !f)}
        onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); e.stopPropagation(); setFlipped((f) => !f); } }}
        className="flex min-h-[320px] w-full max-w-[640px] cursor-pointer flex-col items-center justify-center gap-5 rounded-2xl border border-solid border-neutral-border bg-surface-card px-10 py-10 shadow-md mobile:px-5">
        <div className="flex items-center gap-2">
          <LevelBadge level={q.level} />
          <span className="text-caption text-subtext-color">{topicName(q.topic)} · {q.subtopic}</span>
        </div>
        {flipped ? (
          <>
            <span className="text-center text-section-header text-default-font"><InlineText text={q.title} /></span>
            <div className="w-full text-left"><MarkdownInline source={q.shortAnswer ?? ""} /></div>
            <span className="text-body text-tertiary-font">Nhấn Space để lật lại</span>
          </>
        ) : (
          <>
            <span className={cx('text-center text-heading-1 text-default-font mobile:text-header')}><InlineText text={q.title} /></span>
            <span className="text-body text-tertiary-font">Nhấn Space để lật thẻ</span>
          </>)}
      </div>

      <div className="flex w-full max-w-[640px] flex-col gap-3">
        <GradeButtonRow preview={preview.data} onGrade={onGrade} grading={grade.isPending} />
        {grade.isError && <ErrorState error={grade.error} />}
        {flipped && q.article && <Link className="text-center text-caption text-subtext-color underline" to={`/articles/${q.article.slug}`}>Mở bài viết: {q.article.title}</Link>}
      </div>
    </div>
  );
}
