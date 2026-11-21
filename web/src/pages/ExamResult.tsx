import { useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { ApiError, api } from '../api/client';
import type { ExamReviewItem } from '../api/types';
import { InlineText } from '../components/InlineText';
import { ErrorState, LevelBadge, LinkButton, Skeleton, cx } from '../components/ui';
import { topicName } from '../lib/labels';
import NotFound from './NotFound';

function ReviewCard({ r }: { r: ExamReviewItem }) {
  return (
    <div className={cx('rounded-xl border p-5', r.correct ? 'border-neutral-border bg-surface-card' : 'border-error-100 bg-error-50')}>
      <div className="mb-2 flex flex-wrap items-center gap-2">
        <span className="text-caption-bold text-default-font">Câu {r.seq}</span>
        <LevelBadge level={r.level} /><span className="text-caption text-subtext-color">{topicName(r.topic)}</span>
        {r.mustKnow && <span className="rounded-md border border-warning-100 bg-warning-50 px-2 py-0.5 text-caption-bold text-warning-800">Kiến thức nền tảng</span>}
        <span className={cx('ml-auto rounded-md px-2 py-0.5 text-caption-bold', r.correct ? 'bg-success-50 text-success-800' : 'bg-error-100 text-error-800')}>{r.correct ? 'Đúng' : r.selected.length === 0 ? 'Bỏ trống' : 'Sai'}</span>
      </div>
      <p className="mb-3 text-body-bold text-default-font"><InlineText text={r.question} /></p>
      <ul className="mb-3 flex flex-col gap-1.5">
        {r.options.map((o, i) => {
          const right = r.correctAnswers.includes(i); const chosen = r.selected.includes(i);
          return (
            <li key={i} className={cx('flex items-start gap-2 rounded-md border px-3 py-2 text-body', right ? 'border-success-100 bg-success-50 text-success-800' : chosen ? 'border-error-100 bg-error-100 text-error-800' : 'border-neutral-border bg-default-background text-default-font')}>
              <span className="font-semibold">{String.fromCharCode(65 + i)}.</span><span className="grow"><InlineText text={o} /></span>
              {right && <span className="text-caption-bold">Đáp án đúng</span>}{chosen && !right && <span className="text-caption-bold">Bạn chọn</span>}{chosen && right && <span className="text-caption-bold">Bạn chọn</span>}
            </li>);
        })}
      </ul>
      <p className="text-body text-subtext-color"><b className="text-default-font">Giải thích: </b><InlineText text={r.explanation} /></p>
    </div>
  );
}

export default function ExamResultPage() {
  const { id = '' } = useParams();
  const q = useQuery({ queryKey: ['exam-result', id], queryFn: () => api.examResult(id), staleTime: Infinity });
  const [all, setAll] = useState(false);
  if (q.isLoading) return <div className="mx-auto w-full max-w-3xl space-y-4"><Skeleton className="h-32 w-full" /><Skeleton className="h-64 w-full" /></div>;
  if (q.isError) return q.error instanceof ApiError && q.error.status === 404 ? <NotFound what="kết quả" /> : <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  const r = q.data;
  if (!r) return null;
  const wrong = r.review.filter((x) => !x.correct);
  const shown = all ? r.review : wrong;
  const reasons: string[] = [];
  if (!r.passed) {
    if (r.failedMustKnow) reasons.push(`Sai ${r.mustKnowWrong}/${r.mustKnowTotal} câu kiến thức nền tảng bắt buộc.`);
    if (r.correct < r.passMark) reasons.push(`Chỉ đúng ${r.correct}/${r.total} câu, cần ít nhất ${r.passMark}/${r.total} (trên 45 câu).`);
  }
  return (
    <div className="mx-auto flex w-full max-w-3xl flex-col gap-6">
      <div className={cx('rounded-2xl border p-8 text-center', r.passed ? 'border-success-100 bg-success-50' : 'border-error-100 bg-error-50')} role="status">
        <div className={cx('text-heading-1 mobile:text-header', r.passed ? 'text-success-800' : 'text-error-800')}>{r.passed ? 'ĐẠT' : 'TRƯỢT'}</div>
        <div className="mt-1 text-header text-default-font">{r.correct}/{r.total} câu đúng</div>
        <div className="mt-1 text-body text-subtext-color">{r.title} · {Math.floor(r.durationSeconds / 60)} phút {r.durationSeconds % 60} giây</div>
        {reasons.length > 0 && <ul className="mx-auto mt-3 max-w-md list-disc pl-5 text-left text-body text-error-800">{reasons.map((x) => <li key={x}>{x}</li>)}</ul>}
        {r.passed && <p className="mt-2 text-body text-success-800">Đúng trên 45/50 câu và đúng toàn bộ {r.mustKnowTotal} câu kiến thức nền tảng.</p>}
        <div className="mt-5 flex flex-wrap justify-center gap-2"><LinkButton to="/exams" variant="primary">Về danh sách bài thi</LinkButton></div>
      </div>

      <section aria-labelledby="rv">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <h2 id="rv" className="text-subheader text-default-font">{all ? 'Toàn bộ đáp án' : `Các câu chưa đúng (${wrong.length})`}</h2>
          <button type="button" className="text-body-bold text-brand-700 hover:underline" onClick={() => setAll((v) => !v)}>{all ? 'Chỉ xem câu sai' : 'Xem tất cả 50 câu'}</button>
        </div>
        {shown.length === 0 ? <p className="text-body text-tertiary-font">Bạn đã trả lời đúng tất cả các câu.</p>
          : <div className="flex flex-col gap-4">{shown.map((x) => <ReviewCard key={x.id} r={x} />)}</div>}
        <p className="mt-6 text-caption text-tertiary-font">Muốn ôn lại kiến thức? <Link className="underline" to="/articles">Đọc bài viết</Link> hoặc <Link className="underline" to="/quiz">làm trắc nghiệm theo chủ đề</Link>.</p>
      </section>
    </div>
  );
}
