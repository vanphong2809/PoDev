import { useEffect, useRef, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, api } from '../api/client';
import type { ExamAnswers, ExamAttemptView } from '../api/types';
import { InlineText } from '../components/InlineText';
import { Button, ErrorState, LevelBadge, Skeleton, cx } from '../components/ui';
import { topicName } from '../lib/labels';
import NotFound from './NotFound';

export default function ExamRun() {
  const { id = '' } = useParams();
  const q = useQuery({ queryKey: ['exam-attempt', id], queryFn: () => api.examAttempt(id), staleTime: Infinity, gcTime: 0, retry: false });
  if (q.isLoading) return <div className="mx-auto w-full max-w-3xl space-y-4"><Skeleton className="h-8 w-64" /><Skeleton className="h-64 w-full" /></div>;
  if (q.isError) {
    // Bài đã nộp hoặc không thuộc về bạn
    if (q.error instanceof ApiError && q.error.status === 409) return <ErrorState error={new ApiError(409, 'Bài thi này đã được nộp. Xem kết quả trong Lịch sử làm bài.')} />;
    return q.error instanceof ApiError && q.error.status === 404 ? <NotFound what="lượt làm bài" /> : <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  }
  if (!q.data) return null;
  return <Run d={q.data} />;
}

function Run({ d }: { d: ExamAttemptView }) {
  const nav = useNavigate();
  const qc = useQueryClient();
  const [answers, setAnswers] = useState<ExamAnswers>(d.answers ?? {});
  const [idx, setIdx] = useState(0);
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const saved = useRef(JSON.stringify(d.answers ?? {}));

  // Lưu tạm sau mỗi lần chọn (debounce 1,5 giây) để tải lại trang vẫn làm tiếp được.
  useEffect(() => {
    const cur = JSON.stringify(answers);
    if (cur === saved.current) return;
    const t = setTimeout(() => { api.saveExamAnswers(d.attemptId, answers).then(() => { saved.current = cur; }).catch(() => { /* thử lại ở lần đổi sau */ }); }, 1500);
    return () => clearTimeout(t);
  }, [answers, d.attemptId]);

  const q = d.questions[idx];
  const sel = answers[q.id] ?? [];
  const answered = d.questions.filter((x) => (answers[x.id]?.length ?? 0) > 0).length;
  const unanswered = d.total - answered;

  const toggle = (i: number) => setAnswers((a) => {
    const cur = a[q.id] ?? [];
    const next = q.type === 'single' ? [i] : cur.includes(i) ? cur.filter((x) => x !== i) : [...cur, i].sort();
    return { ...a, [q.id]: next };
  });

  const submit = async () => {
    setBusy(true); setErr(null);
    try {
      const r = await api.submitExam(d.attemptId, answers);
      for (const k of ['exams', 'exam-history', 'dashboard', 'progress']) qc.invalidateQueries({ queryKey: [k] });
      qc.setQueryData(['exam-result', d.attemptId], r);
      nav(`/exams/attempts/${d.attemptId}/result`, { replace: true });
    } catch (e) { setErr(e instanceof ApiError ? e.message : 'Không nộp được bài, thử lại.'); setBusy(false); }
  };

  return (
    <div className="mx-auto flex w-full max-w-[960px] flex-col gap-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div><h1 className="text-header text-default-font">{d.title}</h1>
          <p className="text-caption text-subtext-color">Câu {idx + 1}/{d.total} · đã trả lời {answered}/{d.total}</p></div>
        <Button variant="primary" onClick={() => setConfirm(true)}>Nộp bài</Button>
      </div>

      <div className="grid gap-5 md:grid-cols-[minmax(0,1fr)_220px]">
        <div className="flex flex-col gap-4 rounded-xl border border-neutral-border bg-surface-card p-6">
          <div className="flex flex-wrap items-center gap-2">
            <LevelBadge level={q.level} />
            <span className="text-caption text-subtext-color">{topicName(q.topic)}</span>
            <span className="rounded-md bg-neutral-100 px-2 py-0.5 text-caption text-neutral-700">{q.type === 'single' ? 'Chọn 1 đáp án' : 'Chọn nhiều đáp án'}</span>
          </div>
          <h2 className="text-subheader text-default-font"><InlineText text={q.question} /></h2>
          <div role={q.type === 'single' ? 'radiogroup' : 'group'} aria-label="Các phương án" className="flex flex-col gap-2">
            {q.options.map((o, i) => {
              const on = sel.includes(i);
              return (
                <button key={i} type="button" role={q.type === 'single' ? 'radio' : 'checkbox'} aria-checked={on} onClick={() => toggle(i)}
                  className={cx('flex items-start gap-3 rounded-lg border px-4 py-3 text-left text-body', on ? 'border-brand-200 bg-brand-50 text-brand-700' : 'border-neutral-border bg-default-background text-default-font hover:bg-neutral-100')}>
                  <span className={cx('mt-0.5 flex h-5 w-5 flex-none items-center justify-center border text-caption-bold', q.type === 'single' ? 'rounded-full' : 'rounded-sm', on ? 'border-brand-600 bg-brand-600 text-on-brand' : 'border-strong-border')}>{on ? '✓' : String.fromCharCode(65 + i)}</span>
                  <span><InlineText text={o} /></span>
                </button>);
            })}
          </div>
          <div className="flex items-center justify-between pt-2">
            <Button disabled={idx === 0} onClick={() => setIdx(idx - 1)}>Câu trước</Button>
            <Button disabled={idx === d.total - 1} onClick={() => setIdx(idx + 1)}>Câu sau</Button>
          </div>
        </div>

        <nav aria-label="Danh sách câu hỏi" className="rounded-xl border border-neutral-border bg-subtle-background p-4">
          <div className="mb-2 text-caption-bold text-tertiary-font">CÁC CÂU HỎI</div>
          <div className="grid grid-cols-5 gap-1.5">
            {d.questions.map((x, i) => {
              const done = (answers[x.id]?.length ?? 0) > 0;
              return <button key={x.id} type="button" onClick={() => setIdx(i)} aria-label={`Câu ${i + 1}${done ? ', đã trả lời' : ''}`} aria-current={i === idx}
                className={cx('h-8 rounded-md border text-caption-bold', i === idx ? 'border-brand-600 bg-brand-600 text-on-brand' : done ? 'border-brand-200 bg-brand-50 text-brand-700' : 'border-neutral-border bg-default-background text-subtext-color')}>{i + 1}</button>;
            })}
          </div>
        </nav>
      </div>

      {confirm && (
        <div role="dialog" aria-modal="true" aria-label="Xác nhận nộp bài" className="fixed inset-0 z-40 grid place-items-center bg-black/40 p-4">
          <div className="w-full max-w-md rounded-xl border border-neutral-border bg-surface-card p-6 shadow-lg">
            <h2 className="mb-2 text-subheader text-default-font">Nộp bài?</h2>
            <p className="mb-4 text-body text-subtext-color">{unanswered > 0 ? `Bạn còn ${unanswered} câu chưa trả lời (tính là sai). ` : ''}Sau khi nộp bạn không thể sửa đáp án.</p>
            {err && <div role="alert" className="mb-3 rounded-md bg-error-50 px-3 py-2 text-body text-error-800">{err}</div>}
            <div className="flex justify-end gap-2"><Button onClick={() => setConfirm(false)} disabled={busy}>Làm tiếp</Button><Button variant="primary" loading={busy} onClick={submit}>Nộp bài</Button></div>
          </div>
        </div>)}
    </div>
  );
}
