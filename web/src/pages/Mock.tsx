import { useEffect, useRef, useState } from 'react';
import { Link, Navigate, useNavigate, useParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, ApiError } from '../api/client';
import type { Grade, LevelSlug, MockItem, MockSessionView, TopicSlug } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { useMockHistory, useStopwatch, useTopicOptions } from '../lib/hooks';
import { LEVELS, formatSeconds, gradeName, levelName, topicName } from '../lib/labels';
import { AnswerPanel } from '../components/AnswerPanel';
import { Chip } from '../components/FilterBar';
import { Button, Card, EmptyState, ErrorState, LevelBadge, LinkButton, ListSkeleton, PageHeader, ProgressBar, Skeleton } from '../components/ui';
import { IconPlay } from '../components/icons';
import NotFound from './NotFound';
import { InlineText } from '../components/InlineText';

const COUNTS = [5, 10, 15, 20];

function RequireLogin() {
  return <>
    <PageHeader title="Phỏng vấn thử" subtitle="Một phiên hỏi đáp ngẫu nhiên, tự chấm, có điểm tổng kết." />
    <EmptyState title="Đăng nhập để phỏng vấn thử" hint="Kết quả mỗi phiên được lưu để bạn theo dõi tiến bộ."
      action={<LinkButton to="/login" variant="primary">Đăng nhập</LinkButton>} />
  </>;
}

export function MockSetup() {
  const { user } = useAuth();
  const nav = useNavigate();
  const [topic, setTopic] = useState<TopicSlug | undefined>();
  const topicOptions = useTopicOptions();
  const [level, setLevel] = useState<LevelSlug | undefined>();
  const [count, setCount] = useState(10);
  const [frequentOnly, setFrequentOnly] = useState(false);
  const history = useMockHistory();
  const create = useMutation({
    mutationFn: () => api.createMock({ topic: topic ?? null, level: level ?? null, frequentOnly, count }),
    onSuccess: (s) => nav(`/mock/${s.id}`),
  });
  if (!user) return <RequireLogin />;

  return (
    <>
      <PageHeader title="Phỏng vấn thử" subtitle="Một phiên hỏi đáp ngẫu nhiên, tự chấm, có điểm tổng kết." />
      <div className="grid gap-6 lg:grid-cols-[1fr_340px]">
        <Card className="flex flex-col gap-6 p-6">
          <fieldset><legend className="mb-2 text-body-bold text-default-font">Chủ đề</legend>
            <div className="flex flex-wrap gap-2"><Chip active={!topic} onClick={() => setTopic(undefined)}>Tất cả</Chip>
              {topicOptions.map((t) => <Chip key={t.slug} active={topic === t.slug} onClick={() => setTopic(t.slug)}>{t.name}</Chip>)}</div></fieldset>
          <fieldset><legend className="mb-2 text-body-bold text-default-font">Cấp độ</legend>
            <div className="flex flex-wrap gap-2"><Chip active={!level} onClick={() => setLevel(undefined)}>Mọi cấp độ</Chip>
              {LEVELS.map((l) => <Chip key={l.slug} active={level === l.slug} onClick={() => setLevel(l.slug)}>{l.name}</Chip>)}</div></fieldset>
          <fieldset><legend className="mb-2 text-body-bold text-default-font">Số câu</legend>
            <div className="flex flex-wrap gap-2">{COUNTS.map((c) => <Chip key={c} active={count === c} onClick={() => setCount(c)}>{c} câu</Chip>)}</div></fieldset>
          <label className="flex items-center gap-2 text-body text-default-font">
            <input type="checkbox" checked={frequentOnly} onChange={(e) => setFrequentOnly(e.target.checked)} className="h-4 w-4 accent-brand-600" />
            Chỉ câu hay hỏi
          </label>
          {create.isError && <ErrorState error={create.error} />}
          <Button variant="primary" size="lg" loading={create.isPending} onClick={() => create.mutate()}><IconPlay size={16} />Bắt đầu</Button>
        </Card>

        <section aria-labelledby="hist">
          <h2 id="hist" className="mb-3 text-subheader text-default-font">Phiên gần đây</h2>
          {history.isLoading ? <ListSkeleton rows={3} /> : history.isError ? <ErrorState error={history.error} onRetry={() => history.refetch()} />
            : !history.data?.length ? <p className="text-body text-tertiary-font">Chưa có phiên nào.</p>
            : <ul className="flex flex-col gap-2">{history.data.map((h) => (
              <li key={h.id}><Link to={h.status === 'FINISHED' ? `/mock/${h.id}/result` : `/mock/${h.id}`}
                className="flex items-center justify-between rounded-lg border border-neutral-border bg-surface-card p-3 hover:border-neutral-300">
                <span className="min-w-0"><span className="block truncate text-body-bold text-default-font">{h.topic ? topicName(h.topic) : 'Tất cả chủ đề'}{h.level ? ` · ${levelName(h.level)}` : ''}</span>
                  <span className="text-caption text-tertiary-font">{new Date(h.startedAt).toLocaleDateString('vi-VN')} · {h.answered}/{h.totalQuestions} câu</span></span>
                <span className="text-subheader text-brand-700">{h.status === 'FINISHED' && h.scorePercent != null ? `${h.scorePercent}%` : 'Tiếp tục'}</span>
              </Link></li>))}</ul>}
        </section>
      </div>
    </>
  );
}

export function MockRun() {
  const { id = '' } = useParams();
  const { user } = useAuth();
  const nav = useNavigate();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['mock', id, user?.id], queryFn: () => api.mock(id), enabled: !!user, staleTime: Infinity });
  const [pos, setPos] = useState<number | null>(null);
  const [answers, setAnswers] = useState<Record<string, Grade>>({});
  const [startedFlag, setStartedFlag] = useState(false);
  const busy = useRef(false);

  const items: MockItem[] = q.data?.items ?? [];
  // Mở lại phiên dở: nhảy tới câu chưa trả lời đầu tiên.
  useEffect(() => {
    if (!q.data || startedFlag) return;
    const firstOpen = q.data.items.findIndex((i) => i.grade == null);
    setPos(firstOpen < 0 ? 0 : firstOpen);
    setStartedFlag(true);
  }, [q.data, startedFlag]);

  const cur = pos != null ? items[pos] : undefined;
  const elapsed = useStopwatch(cur?.question.id);

  const answer = useMutation({
    mutationFn: ({ qid, grade, sec }: { qid: string; grade: Grade; sec: number }) => api.answerMock(id, qid, grade, sec),
  });
  const finish = useMutation({
    mutationFn: () => api.finishMock(id),
    onSuccess: (r) => {
      qc.setQueryData(['mock-result', id, user?.id], r);
      for (const k of ['mock-history', 'progress', 'dashboard', 'questions', 'question']) qc.invalidateQueries({ queryKey: [k] });
      nav(`/mock/${id}/result`, { replace: true });
    },
  });

  if (!user) return <RequireLogin />;
  if (q.isLoading) return <ListSkeleton rows={2} />;
  if (q.isError) return q.error instanceof ApiError && q.error.status === 404 ? <NotFound what="phiên phỏng vấn" /> : <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  const s: MockSessionView | undefined = q.data;
  if (!s || pos == null) return null;
  if (s.status === 'FINISHED') return <Navigate to={`/mock/${id}/result`} replace />;

  const gradeOf = (i: MockItem) => answers[i.question.id] ?? i.grade;
  const answeredCount = items.filter((i) => gradeOf(i) != null).length;
  const isLast = pos >= items.length - 1;

  const next = () => { if (!isLast) setPos(pos + 1); };
  const onGrade = (g: Grade) => {
    if (!cur || busy.current) return;
    busy.current = true;
    answer.mutate({ qid: cur.question.id, grade: g, sec: elapsed() }, {
      onSuccess: () => { setAnswers((a) => ({ ...a, [cur.question.id]: g })); if (!isLast) setPos(pos + 1); },
      onSettled: () => { busy.current = false; },
    });
  };

  return (
    <div className="mx-auto max-w-3xl">
      <div className="mb-4 flex items-center justify-between gap-3">
        <h1 className="text-section-header text-default-font">Phỏng vấn thử</h1>
        <Button variant="secondary" loading={finish.isPending} onClick={() => finish.mutate()}>Kết thúc & xem điểm</Button>
      </div>
      <div className="mb-2 flex items-center gap-3">
        <div className="flex-1"><ProgressBar value={answeredCount} max={items.length} label="Số câu đã trả lời" /></div>
        <span className="text-caption text-tertiary-font">Đã trả lời {answeredCount}/{items.length}</span>
      </div>
      <div className="-mx-4 mb-4 flex gap-1.5 overflow-x-auto px-4 md:mx-0 md:flex-wrap md:px-0" role="tablist" aria-label="Danh sách câu">
        {items.map((it, i) => (
          <button key={it.question.id} role="tab" aria-selected={i === pos} aria-label={`Câu ${i + 1}${gradeOf(it) ? ' đã trả lời' : ''}`} onClick={() => setPos(i)}
            className={`h-8 w-8 shrink-0 rounded-md border text-caption-bold ${i === pos ? 'border-brand-600 bg-brand-600 text-white'
              : gradeOf(it) ? 'border-brand-200 bg-brand-50 text-brand-700' : 'border-neutral-border text-subtext-color'}`}>{i + 1}</button>
        ))}
      </div>

      {cur && (<>
        <Card className="mb-4 p-6">
          <div className="mb-3 flex flex-wrap items-center gap-2">
            <span className="text-caption-bold text-brand-700">Câu {pos + 1}/{items.length}</span>
            <LevelBadge level={cur.question.level} />
            <span className="text-caption text-tertiary-font">{topicName(cur.question.topic)} · {cur.question.subtopic}</span>
          </div>
          <h2 className="text-header text-default-font"><InlineText text={cur.question.title} /></h2>
          <p className="mt-2 text-caption text-tertiary-font">Gợi ý {formatSeconds(cur.question.estimatedSeconds)}</p>
          {gradeOf(cur) && <p className="mt-2 text-body-bold text-success-600">Bạn đã chấm: {gradeName(gradeOf(cur)!)} (chấm lại sẽ ghi đè)</p>}
        </Card>
        <AnswerPanel key={cur.question.id} q={cur.question} hotkeys onGrade={onGrade} grading={answer.isPending} showArticleLink={false} />
        {answer.isError && <div className="mt-3"><ErrorState error={answer.error} /></div>}
        <div className="mt-6 flex justify-between">
          <Button variant="ghost" disabled={pos === 0} onClick={() => setPos(pos - 1)}>Câu trước</Button>
          {isLast
            ? <Button variant="primary" loading={finish.isPending} onClick={() => finish.mutate()}>Kết thúc & xem điểm</Button>
            : <Button variant="ghost" onClick={next}>Bỏ qua</Button>}
        </div>
        {finish.isError && <div className="mt-3"><ErrorState error={finish.error} /></div>}
      </>)}
    </div>
  );
}

export function MockResultPage() {
  const { id = '' } = useParams();
  const { user } = useAuth();
  const q = useQuery({ queryKey: ['mock-result', id, user?.id], queryFn: () => api.finishMock(id), enabled: !!user, staleTime: Infinity });
  if (!user) return <RequireLogin />;
  if (q.isLoading) return <div className="space-y-4"><Skeleton className="h-40 w-full" /><Skeleton className="h-60 w-full" /></div>;
  if (q.isError) return q.error instanceof ApiError && q.error.status === 404 ? <NotFound what="kết quả" /> : <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  const r = q.data;
  if (!r) return null;
  const tone = r.scorePercent >= 75 ? 'text-success-600' : r.scorePercent >= 50 ? 'text-warning-600' : 'text-error-600';

  return (
    <div className="mx-auto max-w-3xl">
      <PageHeader title="Kết quả phỏng vấn thử" />
      <Card className="mb-6 flex flex-col items-center gap-1 p-8 text-center">
        <div className={`text-[56px] font-bold leading-none ${tone}`}>{r.scorePercent}%</div>
        <div className="text-body text-subtext-color">Trả lời {r.answered}/{r.totalQuestions} câu · trung bình {formatSeconds(r.averageSeconds)}/câu</div>
        {r.answered < r.totalQuestions && <div className="text-caption text-tertiary-font">Câu bỏ qua được tính 0 điểm.</div>}
      </Card>

      {r.byTopic.length > 0 && (
        <section className="mb-6" aria-labelledby="bt">
          <h2 id="bt" className="mb-3 text-subheader text-default-font">Theo chủ đề</h2>
          <Card className="flex flex-col gap-4 p-5">
            {r.byTopic.map((t) => (
              <div key={t.topic}>
                <div className="mb-1 flex justify-between text-body"><span className="text-default-font">{t.name}</span><span className="text-subtext-color">{t.scorePercent}% · {t.answered} câu</span></div>
                <ProgressBar value={t.scorePercent} label={t.name} />
              </div>))}
          </Card>
        </section>
      )}

      <section className="mb-8" aria-labelledby="wk">
        <h2 id="wk" className="mb-3 text-subheader text-default-font">Cần ôn lại</h2>
        {r.weakQuestions.length === 0 ? <p className="text-body text-tertiary-font">Không có câu nào yếu. Rất tốt!</p> : (
          <ul className="flex flex-col gap-2">{r.weakQuestions.map((w) => (
            <li key={w.id}><Link to={`/questions/${w.id}`} className="flex items-center justify-between gap-3 rounded-lg border border-neutral-border bg-surface-card p-3 hover:border-neutral-300">
              <span className="min-w-0"><span className="block truncate text-body-bold text-default-font"><InlineText text={w.title} /></span><span className="text-caption text-tertiary-font">{topicName(w.topic)}</span></span>
              <span className="shrink-0 text-caption-bold text-error-600">{gradeName(w.grade)}</span></Link></li>))}</ul>)}
      </section>
      <div className="flex gap-2"><LinkButton to="/mock" variant="primary">Phiên mới</LinkButton><LinkButton to="/review">Ôn tập</LinkButton></div>
    </div>
  );
}
