import { useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { ApiError } from '../api/client';
import type { Grade, QuestionDetail as QuestionDetailData } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { useGrade, useGradePreview, useQuestion, useQuestionPosition, useStopwatch } from '../lib/hooks';
import { formatInterval, gradeName, topicName } from '../lib/labels';
import { InlineText } from '../components/InlineText';
import { QuestionAnswer } from '../components/QuestionAnswer';
import { Button, ErrorState, LevelBadge, MasteryBadge, Skeleton } from '../components/ui';
import NotFound from './NotFound';

// MOCK: Questions/Detail – đoạn dẫn chung (docs/MOCK_DATA.md). Thiết kế có gợi ý riêng cho từng câu (vd. "nêu cấu hình ở producer, broker và consumer"); content chưa có trường này.
const LEAD = 'Hãy trả lời như đang ở vòng phỏng vấn: nói to hoặc viết nhanh các ý chính trước, sau đó mới bấm hiện đáp án để so sánh.';

function QuestionView({ d }: { d: QuestionDetailData }) {
  const { user } = useAuth();
  const nav = useNavigate();
  const pos = useQuestionPosition(d.id);
  const grade = useGrade();
  const preview = useGradePreview(d.id);
  const elapsed = useStopwatch(d.id);
  const [revealed, setRevealed] = useState(false);
  const [result, setResult] = useState<string | null>(null);

  // Space / Enter để hiện đáp án (khi chưa hiện). Sau khi hiện, AnswerPanel tự xử lý phím tắt.
  useEffect(() => {
    if (revealed) return;
    const on = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      if (t && (['INPUT', 'TEXTAREA', 'BUTTON', 'A', 'SELECT'].includes(t.tagName) || t.isContentEditable)) return;
      if (e.metaKey || e.ctrlKey || e.altKey) return;
      if (e.key === ' ' || e.key === 'Enter') { e.preventDefault(); setRevealed(true); }
    };
    window.addEventListener('keydown', on);
    return () => window.removeEventListener('keydown', on);
  }, [revealed]);

  const onGrade = (g: Grade) => grade.mutate({ id: d.id, grade: g, seconds: elapsed() }, {
    onSuccess: (r) => setResult(`Đã chấm “${gradeName(g)}” — ôn lại sau ${formatInterval((new Date(r.nextDueAt).getTime() - Date.now()) / 1000)}.`),
  });
  const skip = () => nav(pos.data?.nextId ? `/questions/${pos.data.nextId}` : '/questions');

  return (
    <div className="mx-auto flex w-full max-w-[720px] flex-col items-start gap-6 pt-2">
      <span className="text-caption text-subtext-color">
        <Link to="/questions" className="hover:underline">Bộ câu hỏi</Link> / <Link to={`/questions?topic=${d.topic}`} className="hover:underline">{topicName(d.topic)}</Link>
        {pos.data && ` · Câu ${pos.data.position}/${pos.data.total}`}
      </span>

      <div className="flex w-full flex-wrap items-center gap-2">
        <LevelBadge level={d.level} />
        {d.frequent && <span className="flex h-6 items-center rounded-md border border-solid border-transparent bg-neutral-100 px-2 text-caption text-neutral-700">Hay gặp</span>}
        {!revealed && <MasteryBadge mastery={d.state?.mastery ?? 'NEW'} />}
      </div>

      <h1 className="text-heading-1 text-default-font mobile:text-header"><InlineText text={d.title} /></h1>
      {!revealed && <span className="text-article-lead text-subtext-color mobile:text-subheader">{LEAD}</span>}

      {revealed ? (
        <>
          <QuestionAnswer q={d} preview={preview.data} onGrade={user ? onGrade : undefined} grading={grade.isPending} resultMessage={result} onNext={skip} />
          {grade.isError && <ErrorState error={grade.error} />}
        </>
      ) : (
        <div className="flex w-full flex-col items-center gap-4 rounded-xl border border-dashed border-strong-border bg-subtle-background px-8 py-12 text-center">
          <span className="text-subheader text-default-font">Đáp án đang được ẩn</span>
          <span className="text-body text-subtext-color">Nói to hoặc viết nhanh câu trả lời của bạn trước khi xem.</span>
          <Button variant="primary" size="lg" onClick={() => setRevealed(true)}>Hiện đáp án (Space)</Button>
        </div>)}

      {!revealed && <div className="flex w-full items-center justify-between gap-2">
        {d.article
          ? <Button variant="ghost" className="min-w-0 max-w-[calc(100%-6rem)]" title={d.article.title} onClick={() => nav(`/articles/${d.article!.slug}`)}><span className="truncate">Đọc bài chuyên sâu: {d.article.title}</span></Button>
          : <span />}
        <Button variant="ghost" onClick={skip}>Bỏ qua</Button>
      </div>}
    </div>
  );
}

export default function QuestionDetail() {
  const { id = '' } = useParams();
  const q = useQuestion(id);
  if (q.isLoading) return <div className="mx-auto w-full max-w-[720px] space-y-4 pt-2"><Skeleton className="h-4 w-48" /><Skeleton className="h-6 w-64" /><Skeleton className="h-12 w-full" /><Skeleton className="h-56 w-full" /></div>;
  if (q.isError) return q.error instanceof ApiError && q.error.status === 404 ? <NotFound what="câu hỏi" /> : <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  if (!q.data) return null;
  return <QuestionView key={q.data.id} d={q.data} />;
}
