import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { ApiError, api } from '../api/client';
import { useExamHistory, useExams } from '../lib/hooks';
import { Async, Button, Card, PageHeader } from '../components/ui';
import { FilterChip } from '../components/FilterChips';
import type { ExamSummary } from '../api/types';

const PASS_NOTE = 'Đạt khi đúng trên 45/50 câu và không sai câu kiến thức nền tảng nào.';

type ExamFilter = 'all' | 'new' | 'doing' | 'failed' | 'passed';
const FILTERS: { key: ExamFilter; label: string; match: (e: ExamSummary) => boolean }[] = [
  { key: 'all', label: 'Tất cả', match: () => true },
  { key: 'new', label: 'Chưa thi', match: (e) => e.attempts === 0 && !e.inProgressAttemptId },
  { key: 'doing', label: 'Đang làm dở', match: (e) => !!e.inProgressAttemptId },
  { key: 'failed', label: 'Chưa đạt', match: (e) => e.attempts > 0 && !e.passedBefore },
  { key: 'passed', label: 'Đã đạt', match: (e) => e.passedBefore },
];

function fmtDuration(s: number) { const m = Math.floor(s / 60); return `${m} phút ${s % 60} giây`; }

export default function Exams() {
  const exams = useExams();
  const history = useExamHistory();
  const nav = useNavigate();
  const [busy, setBusy] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [filter, setFilter] = useState<ExamFilter>('all');

  const start = async (id: string) => {
    setBusy(id); setErr(null);
    try { const a = await api.startExam(id); nav(`/exams/attempts/${a.attemptId}`); }
    catch (e) { setErr(e instanceof ApiError ? e.message : 'Không bắt đầu được bài thi.'); setBusy(null); }
  };

  return (
    <div className="flex w-full flex-col gap-6">
      <PageHeader className="" title="Bài thi trắc nghiệm" subtitle={exams.data ? `${exams.data.length} đề tổng hợp nhiều chủ đề, mỗi đề 50 câu.` : 'Đề tổng hợp nhiều chủ đề, mỗi đề 50 câu.'} />
      <div className="rounded-lg border border-brand-200 bg-brand-50 px-5 py-4 text-body text-default-font">
        <div className="mb-1 text-body-bold text-brand-700">Thể lệ</div>
        <ul className="list-disc space-y-1 pl-5">
          <li>Mỗi đề gồm 50 câu: 45 câu chọn 1 trong 4 đáp án và 5 câu chọn nhiều đáp án (chọn đủ và đúng mới được điểm).</li>
          <li>Có 5 câu <b>kiến thức nền tảng</b> bắt buộc: sai bất kỳ câu nào là <b>trượt</b>, dù tổng điểm cao.</li>
          <li>{PASS_NOTE}</li>
          <li>Kết quả và đáp án chi tiết được lưu lại sau mỗi lần nộp bài.</li>
        </ul>
      </div>
      {err && <div role="alert" className="rounded-md bg-error-50 px-3 py-2 text-body text-error-800">{err}</div>}
      <Async q={exams} rows={3}>
        {(all) => {
          if (all.length === 0) return <p className="text-body text-tertiary-font">Chưa có bài thi nào.</p>;
          const list = all.filter(FILTERS.find((f) => f.key === filter)!.match);
          const passed = all.filter((e) => e.passedBefore).length;
          return <div className="flex flex-col gap-4">
          <div className="flex flex-wrap items-center gap-2">
            {FILTERS.map((f) => <FilterChip key={f.key} active={filter === f.key} onClick={() => setFilter(f.key)}>{f.label} ({all.filter(f.match).length})</FilterChip>)}
            <span className="ml-auto text-caption text-tertiary-font">Đã đạt {passed}/{all.length} đề</span>
          </div>
          {list.length === 0
          ? <p className="text-body text-tertiary-font">Không có đề nào ở mục này.</p>
          : <div className="grid grid-cols-[minmax(0,1fr)] gap-4 md:grid-cols-2 xl:grid-cols-3">
            {list.map((e) => (
              <Card key={e.id} className="flex flex-col gap-3 p-5">
                <div className="flex items-start justify-between gap-3">
                  <h2 className="text-subheader text-default-font">{e.title}</h2>
                  {e.passedBefore && <span className="rounded-md border border-success-100 bg-success-50 px-2 py-0.5 text-caption-bold text-success-800">Đã đạt</span>}
                </div>
                <p className="text-body text-subtext-color">{e.description}</p>
                <div className="text-caption text-tertiary-font">
                  {e.attempts === 0 ? 'Chưa thi lần nào' : `Đã thi ${e.attempts} lần · điểm cao nhất ${e.bestCorrect}/${e.questionCount}`}
                </div>
                <div className="mt-auto pt-1">
                  <Button variant="primary" loading={busy === e.id} onClick={() => start(e.id)}>{e.inProgressAttemptId ? 'Tiếp tục làm bài' : e.attempts ? 'Thi lại' : 'Bắt đầu thi'}</Button>
                </div>
              </Card>))}
          </div>}
          </div>;
        }}
      </Async>

      <section aria-labelledby="hist">
        <h2 id="hist" className="mb-3 text-subheader text-default-font">Lịch sử làm bài</h2>
        <Async q={history} rows={2} empty={(d) => d.length === 0 ? <p className="text-body text-tertiary-font">Bạn chưa nộp bài thi nào.</p> : null}>
          {(items) => (
            <div className="flex flex-col gap-2">
              {items.map((h) => (
                <Link key={h.id} to={`/exams/attempts/${h.id}/result`} className="flex flex-wrap items-center gap-3 rounded-lg border border-neutral-border bg-default-background px-4 py-3 hover:bg-subtle-background">
                  <span className="min-w-0 grow basis-40 text-body-bold text-default-font">{h.title}</span>
                  <span className="text-body text-default-font">{h.correct}/{h.total}</span>
                  <span className={h.passed ? 'rounded-md bg-success-50 px-2 py-0.5 text-caption-bold text-success-800' : 'rounded-md bg-error-50 px-2 py-0.5 text-caption-bold text-error-800'}>
                    {h.passed ? 'Đạt' : h.failedMustKnow ? 'Trượt · sai câu nền tảng' : 'Trượt'}
                  </span>
                  <span className="text-caption text-tertiary-font">{fmtDuration(h.durationSeconds)} · {new Date(h.submittedAt).toLocaleString('vi-VN')}</span>
                </Link>))}
            </div>)}
        </Async>
      </section>
    </div>
  );
}
