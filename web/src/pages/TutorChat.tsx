import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, api } from '../api/client';
import type { TutorAnswer, TutorQuestion, TutorReference, TutorSessionView } from '../api/types';
import { Markdown } from '../components/Markdown';
import { Button, Card, ErrorState, LevelBadge, Skeleton, Spinner, cx } from '../components/ui';
import { ANGLE_LABEL, VERDICT_LABEL, buildChat, type ChatMessage } from '../lib/tutorChat';
import { useSpeechInput } from '../lib/useSpeechInput';
import NotFound from './NotFound';
import { useAuth } from '../auth/AuthContext';
import { P } from '../lib/permissions';

const MAX_LEN = 4000;

/** Khung chat Ôn tập với AI: AI hỏi → người dùng trả lời (gõ hoặc nói) → AI chấm, gợi ý, đưa đáp án. */
export default function TutorChat() {
  const { id = '' } = useParams();
  const qc = useQueryClient();
  const key = ['tutor-session', id];
  // AI soạn câu hỏi ở nền: trong lúc đó hỏi lại trạng thái mỗi 2,5 giây.
  const q = useQuery({
    queryKey: key, queryFn: () => api.tutorSession(id), retry: false,
    refetchInterval: (query) => (query.state.data?.waitingNextQuestion && query.state.data.preparingNext ? 2500 : false),
  });
  const [text, setText] = useState('');
  const [voiceUsed, setVoiceUsed] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const baseText = useRef('');
  const bottom = useRef<HTMLDivElement>(null);

  const speech = useSpeechInput((finalText, interim) => {
    setText((baseText.current + ' ' + finalText + interim).trim().slice(0, MAX_LEN));
    setVoiceUsed(true);
  });

  const act = useMutation({
    mutationFn: (fn: () => Promise<TutorSessionView>) => fn(),
    onMutate: () => setErr(null),
    onSuccess: (data) => {
      qc.setQueryData(key, data);
      for (const k of ['tutor-quota', 'tutor-sessions', 'dashboard', 'progress']) qc.invalidateQueries({ queryKey: [k] });
    },
    onError: (e) => setErr(e instanceof ApiError ? e.message : 'Có lỗi xảy ra, vui lòng thử lại.'),
  });

  const s = q.data;
  // Buổi đã kết thúc: bỏ câu đang hỏi dở mà chưa trả lời lần nào.
  const messages = useMemo(() => (s ? buildChat(s.status === 'ENDED'
    ? s.questions.filter((x) => x.status === 'DONE' || x.answers.length > 0) : s.questions) : []), [s]);
  const current = s?.questions.find((x) => x.id === s.currentQuestionId) ?? null;

  useEffect(() => { bottom.current?.scrollIntoView({ behavior: 'smooth', block: 'end' }); }, [messages.length, act.isPending]);

  if (q.isLoading) return <div className="mx-auto w-full max-w-3xl space-y-4"><Skeleton className="h-8 w-64" /><Skeleton className="h-64 w-full" /></div>;
  if (q.isError) return q.error instanceof ApiError && q.error.status === 404
    ? <NotFound what="buổi ôn" /> : <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  if (!s) return null;

  const ended = s.status === 'ENDED';
  const busy = act.isPending;

  const send = () => {
    const t = text.trim();
    if (!t || busy) return;
    if (speech.listening) speech.stop();
    act.mutate(() => api.tutorAnswer(id, t, voiceUsed ? 'VOICE' : 'TEXT'), {
      onSuccess: () => { setText(''); setVoiceUsed(false); baseText.current = ''; },
    });
  };

  const toggleMic = () => {
    if (speech.listening) { speech.stop(); return; }
    baseText.current = text;
    speech.start();
  };

  return (
    <div className="mx-auto flex w-full max-w-3xl flex-col gap-4">
      <div className="flex flex-wrap items-center gap-3">
        <h1 className="text-heading-2 text-default-font">Luyện tự luận với AI</h1>
        <span className="text-body text-subtext-color">
          {ended ? `${s.questionCount} câu đã làm` : s.questions.length > 0 ? `Câu ${s.questions.length}` : 'Chưa có câu hỏi'} · Đạt {s.passedCount}/{s.questionCount}
        </span>
        <span className="text-caption text-tertiary-font">Còn {s.quota.remaining} lượt AI hôm nay</span>
        <div className="ml-auto flex gap-2">
          {!ended && <Button variant="secondary" disabled={busy} onClick={() => act.mutate(() => api.tutorEnd(id))}>Kết thúc</Button>}
          {ended && <Link to="/tutor" className="text-body-bold text-brand-700 hover:underline">Buổi ôn mới</Link>}
        </div>
      </div>

      {ended && <Summary s={s} />}

      <div className="flex flex-col gap-3" aria-live="polite">
        {messages.map((m) => <Message key={m.key} m={m} />)}
        {busy && <AiBubble><span className="text-body text-subtext-color">AI đang xử lý…</span></AiBubble>}
        <div ref={bottom} />
      </div>

      {err && <div role="alert" className="rounded-md bg-error-50 px-3 py-2 text-body text-error-800">{err}</div>}

      {!ended && s.waitingNextQuestion && !busy && (
        s.preparingNext ? (
          <AiBubble>
            <span className="flex items-center gap-2 text-body text-subtext-color">
              <Spinner size={16} /> AI đang soạn câu hỏi… thường mất 10–30 giây, lúc AI quá tải có thể lâu hơn.
            </span>
          </AiBubble>
        ) : (
          <Card className="flex flex-wrap items-center gap-3 p-4">
            <span className={cx('text-body', s.nextError ? 'text-error-800' : 'text-default-font')}>
              {s.nextError ?? 'Chưa có câu hỏi tiếp theo.'}
            </span>
            <Button variant="primary" onClick={() => act.mutate(() => api.tutorNext(id))}>{s.nextError ? 'Thử lại' : 'Câu tiếp theo'}</Button>
          </Card>
        )
      )}

      {!ended && current && (
        <Card className="sticky bottom-20 flex flex-col gap-2 p-3 shadow-md md:bottom-3">
          <label htmlFor="tutor-answer" className="sr-only">Câu trả lời của bạn</label>
          <textarea id="tutor-answer" rows={4} maxLength={MAX_LEN} value={text} disabled={busy}
            onChange={(e) => setText(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) { e.preventDefault(); send(); } }}
            placeholder={speech.listening ? 'Đang nghe… nói câu trả lời của bạn' : 'Nhập câu trả lời (Ctrl+Enter để gửi)'}
            className="w-full resize-y rounded-md border border-neutral-border bg-default-background px-3 py-2 text-body text-default-font outline-none focus:border-brand-600" />
          {speech.error && <p className="text-caption text-error-800">{speech.error}</p>}
          <div className="flex flex-wrap items-center gap-2">
            {speech.supported && (
              <Button variant={speech.listening ? 'primary' : 'secondary'} disabled={busy} onClick={toggleMic}
                aria-pressed={speech.listening} title="Nói câu trả lời">
                <MicIcon /> {speech.listening ? 'Dừng nói' : 'Nói'}
              </Button>
            )}
            <Button variant="secondary" disabled={busy} onClick={() => act.mutate(() => api.tutorDontKnow(id))}>Tôi không biết</Button>
            <Button variant="ghost" disabled={busy} onClick={() => act.mutate(() => api.tutorSkip(id))}>Bỏ qua</Button>
            <span className="ml-auto text-caption text-tertiary-font">{text.length}/{MAX_LEN}</span>
            <Button variant="primary" loading={busy} disabled={!text.trim()} onClick={send}>Gửi</Button>
          </div>
          {!speech.supported && <p className="text-caption text-tertiary-font">Trình duyệt này chưa hỗ trợ nhập bằng giọng nói. Dùng Chrome hoặc Edge để nói câu trả lời.</p>}
        </Card>
      )}
    </div>
  );
}

// ------------------------------------------------------------------ tin nhắn

function AiBubble({ children, tone = 'neutral' }: { children: React.ReactNode; tone?: 'neutral' | 'success' | 'warning' | 'hint' }) {
  const cls = {
    neutral: 'border-neutral-border bg-default-background',
    success: 'border-success-100 bg-success-50',
    warning: 'border-warning-100 bg-warning-50',
    hint: 'border-brand-200 bg-brand-50',
  }[tone];
  return (
    <div className="flex items-start gap-2">
      <span aria-hidden className="mt-1 flex h-7 w-7 flex-none items-center justify-center rounded-full bg-brand-primary text-caption-bold text-on-brand">AI</span>
      <div className={cx('min-w-0 max-w-[85%] rounded-lg border px-4 py-3', cls)}>{children}</div>
    </div>
  );
}

function Message({ m }: { m: ChatMessage }) {
  switch (m.kind) {
    case 'question': return <QuestionMsg q={m.q} />;
    case 'user': return (
      <div className="flex justify-end">
        <div className="max-w-[85%] whitespace-pre-wrap rounded-lg bg-brand-primary px-4 py-3 text-body text-on-brand">
          {m.text}
          {m.mode === 'VOICE' && <span className="ml-2 text-caption opacity-80">(giọng nói)</span>}
        </div>
      </div>);
    case 'feedback': return <FeedbackMsg a={m.a} questionDone={m.questionDone} />;
    case 'hint': return (
      <AiBubble tone="hint">
        <div className="mb-1 text-caption-bold text-brand-700">Gợi ý {m.n}</div>
        <Markdown source={m.text} />
      </AiBubble>);
    case 'reveal': return (
      <AiBubble tone="warning">
        <div className="mb-2 text-caption-bold text-warning-800">Đáp án</div>
        <ReferenceBlock r={m.reference} />
      </AiBubble>);
    case 'skipped': return (
      <AiBubble>
        <div className="text-body text-subtext-color">Đã bỏ qua câu này.</div>
        {m.reference && <details className="mt-2"><summary className="cursor-pointer text-caption-bold text-brand-700">Xem đáp án</summary><div className="mt-2"><ReferenceBlock r={m.reference} /></div></details>}
      </AiBubble>);
  }
}

function QuestionMsg({ q }: { q: TutorQuestion }) {
  const { can } = useAuth();
  const [reporting, setReporting] = useState(false);
  const [reason, setReason] = useState('');
  const [sent, setSent] = useState(false);
  const passed = q.outcome === 'PASSED' || q.outcome === 'PASSED_WITH_HINT';
  const report = async () => {
    if (!reason.trim()) return;
    try { await api.tutorReport(q.id, reason.trim()); setSent(true); setReporting(false); } catch { /* giữ form để thử lại */ }
  };
  return (
    <AiBubble>
      <div className="mb-2 flex flex-wrap items-center gap-2">
        <span className="text-caption-bold text-subtext-color">Câu {q.seq}</span>
        <span className="rounded-md bg-neutral-100 px-2 py-0.5 text-caption-bold text-neutral-700">{q.topicName}</span>
        <LevelBadge level={q.level} />
        <span className="text-caption text-tertiary-font">{ANGLE_LABEL[q.angle] ?? q.angle}</span>
        {passed && <span className="rounded-md bg-success-50 px-2 py-0.5 text-caption-bold text-success-800">{q.outcome === 'PASSED' ? 'Đạt ngay' : 'Đạt sau gợi ý'}</span>}
      </div>
      <Markdown source={q.question} />
      {passed && q.reference && (
        <details className="mt-2"><summary className="cursor-pointer text-caption-bold text-brand-700">Xem đáp án mẫu</summary><div className="mt-2"><ReferenceBlock r={q.reference} /></div></details>
      )}
      {can(P.TUTOR_REPORT) && <div className="mt-2 text-right">
        {sent ? <span className="text-caption text-tertiary-font">Đã gửi báo cáo, cảm ơn bạn.</span>
          : !reporting ? <button type="button" className="text-caption text-tertiary-font hover:underline" onClick={() => setReporting(true)}>Báo câu hỏi/đáp án sai</button>
          : (
            <div className="flex flex-col gap-2 text-left">
              <textarea rows={2} maxLength={1000} value={reason} onChange={(e) => setReason(e.target.value)} placeholder="Câu hỏi hoặc đáp án sai ở đâu?"
                className="w-full rounded-md border border-neutral-border bg-default-background px-3 py-2 text-body" />
              <div className="flex justify-end gap-2">
                <Button size="sm" variant="ghost" onClick={() => setReporting(false)}>Huỷ</Button>
                <Button size="sm" variant="primary" disabled={!reason.trim()} onClick={report}>Gửi báo cáo</Button>
              </div>
            </div>)}
      </div>}
    </AiBubble>
  );
}

/** Danh sách ý còn thiếu chỉ hiện khi câu đã kết thúc, để không lộ đáp án trước khi người học thử lại theo gợi ý. */
function FeedbackMsg({ a, questionDone }: { a: TutorAnswer; questionDone: boolean }) {
  const tone = a.passed ? 'success' : a.verdict === 'PARTIAL' ? 'neutral' : 'warning';
  return (
    <AiBubble tone={tone}>
      <div className="mb-1 flex items-center gap-2">
        <span className={cx('text-body-bold', a.passed ? 'text-success-800' : 'text-default-font')}>
          {a.passed ? 'OK, đạt!' : VERDICT_LABEL[a.verdict]}
        </span>
        <span className="text-caption text-tertiary-font">{a.score}/100</span>
      </div>
      {a.feedback && <p className="text-body text-default-font">{a.feedback}</p>}
      {!a.passed && questionDone && a.missing.length > 0 && (
        <div className="mt-2">
          <div className="text-caption-bold text-subtext-color">Còn thiếu</div>
          <ul className="list-disc pl-5 text-body text-default-font">{a.missing.map((x) => <li key={x}>{x}</li>)}</ul>
        </div>
      )}
      {a.misconceptions.length > 0 && (
        <div className="mt-2">
          <div className="text-caption-bold text-error-800">Chưa chính xác</div>
          <ul className="list-disc pl-5 text-body text-default-font">{a.misconceptions.map((x) => <li key={x}>{x}</li>)}</ul>
        </div>
      )}
    </AiBubble>
  );
}

function ReferenceBlock({ r }: { r: TutorReference }) {
  return (
    <div className="flex flex-col gap-2">
      <Markdown source={r.modelAnswer} />
      <div>
        <div className="text-caption-bold text-subtext-color">Ý chính cần nêu</div>
        <ul className="list-disc pl-5 text-body text-default-font">{r.keyPoints.map((x) => <li key={x}>{x}</li>)}</ul>
      </div>
      {r.pitfalls.length > 0 && (
        <div>
          <div className="text-caption-bold text-subtext-color">Hay nhầm</div>
          <ul className="list-disc pl-5 text-body text-default-font">{r.pitfalls.map((x) => <li key={x}>{x}</li>)}</ul>
        </div>
      )}
    </div>
  );
}

function Summary({ s }: { s: TutorSessionView }) {
  return (
    <Card className="flex flex-col gap-4 p-5">
      <h2 className="text-subheader text-default-font">Tổng kết buổi ôn</h2>
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
        <Stat label="Đạt ngay" value={s.passedFirstTry} tone="text-success-800" />
        <Stat label="Đạt sau gợi ý" value={s.passedWithHint} tone="text-brand-700" />
        <Stat label="Phải xem đáp án" value={s.revealed} tone="text-warning-800" />
        <Stat label="Bỏ qua" value={s.skipped} tone="text-subtext-color" />
      </div>
      {s.topics.length > 0 && (
        <div>
          <div className="mb-2 text-caption-bold text-subtext-color">Theo chủ đề</div>
          <ul className="flex flex-col gap-1">
            {s.topics.map((t) => (
              <li key={t.topic} className="flex items-center justify-between rounded-md bg-subtle-background px-3 py-2 text-body">
                <span className="text-default-font">{t.topicName}</span>
                <span className="text-subtext-color">đạt {t.passed}/{t.asked}</span>
              </li>
            ))}
          </ul>
        </div>
      )}
      <p className="text-caption text-tertiary-font">Đáp án của từng câu xem lại được ngay trong khung chat bên dưới.</p>
    </Card>
  );
}

function Stat({ label, value, tone }: { label: string; value: number; tone: string }) {
  return (
    <div className="rounded-lg border border-neutral-border px-3 py-2">
      <div className={cx('text-heading-2', tone)}>{value}</div>
      <div className="text-caption text-subtext-color">{label}</div>
    </div>
  );
}

function MicIcon() {
  return <svg width={16} height={16} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2} strokeLinecap="round" strokeLinejoin="round" aria-hidden>
    <path d="M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3m7 10v0a7 7 0 0 1-14 0M12 19v3" />
  </svg>;
}
