import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import type { LevelSlug, QuizQuestion, QuizType } from '../api/types';
import { useQuizzes, useTopicOptions, useTopics } from '../lib/hooks';
import { LEVELS, levelName } from '../lib/labels';
import {
  DEFAULT_FILTER, isCorrect, loadBest, matching, optionStatus, percent, pickQuestions, saveBest,
  type BestScore, type OptionStatus, type QuizFilter,
} from '../lib/quiz';
import { CodeBlock } from '../components/CodeBlock';
import { InlineText, plainText } from '../components/InlineText';
import { MarkdownInline } from '../components/Markdown';
import { Button, Card, ErrorState, LevelBadge, LinkButton, PageHeader, ProgressBar, Skeleton, cx } from '../components/ui';
import { IconBook, IconCheck, IconChevronLeft, IconRepeat, IconX } from '../components/icons';
import NotFound from './NotFound';
import { api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import { P } from '../lib/permissions';

type Answers = Record<string, number[]>;
type Phase = { kind: 'setup' } | { kind: 'run'; items: QuizQuestion[]; startedAt: number }
  | { kind: 'result'; items: QuizQuestion[]; answers: Answers; seconds: number };

const LETTERS = ['A', 'B', 'C', 'D'];
const COUNTS = [10, 20, 0]; // 0 = tất cả
const TYPE_LABEL: Record<QuizType, string> = { single: 'Chọn 1 đáp án', multiple: 'Chọn tất cả đáp án đúng' };

export default function Quiz() {
  const { slug = '' } = useParams();
  const topics = useTopics();
  const meta = useTopicOptions().find((t) => t.slug === slug);
  const quiz = useQuizzes(slug);
  const [phase, setPhase] = useState<Phase>({ kind: 'setup' });

  if (!meta) return topics.isLoading ? <Skeleton className="h-10 w-64" /> : <NotFound what="chủ đề" />;

  return (
    <div className="mx-auto max-w-3xl">
      <Link to={`/topics/${slug}`} className="mb-4 inline-flex items-center gap-1 text-body text-subtext-color hover:text-default-font">
        <IconChevronLeft size={16} />{meta.name}
      </Link>
      {quiz.isLoading && <div className="space-y-4"><Skeleton className="h-8 w-2/3" /><Skeleton className="h-48 w-full" /></div>}
      {quiz.isError && <ErrorState error={quiz.error} onRetry={() => quiz.refetch()} />}
      {quiz.data && quiz.data.length === 0 && (
        <p className="text-body text-tertiary-font">Chủ đề này chưa có câu trắc nghiệm.</p>)}
      {quiz.data && quiz.data.length > 0 && (
        phase.kind === 'setup'
          ? <Setup topic={slug} title={meta.name} all={quiz.data} onStart={(items) => setPhase({ kind: 'run', items, startedAt: Date.now() })} />
          : phase.kind === 'run'
            ? <Runner key={phase.items.map((q) => q.id).join()} items={phase.items}
                onFinish={(answers) => setPhase({ kind: 'result', items: phase.items, answers, seconds: Math.round((Date.now() - phase.startedAt) / 1000) })}
                onQuit={() => setPhase({ kind: 'setup' })} />
            : <Result topic={slug} items={phase.items} answers={phase.answers} seconds={phase.seconds}
                onRetryWrong={(items) => setPhase({ kind: 'run', items, startedAt: Date.now() })}
                onRestart={() => setPhase({ kind: 'setup' })} />)}
    </div>
  );
}

// ------------------------------------------------------------------ setup

function Chips<T extends string | number>({ label, value, options, onChange }: {
  label: string; value: T; options: { value: T; label: string }[]; onChange: (v: T) => void;
}) {
  return (
    <div>
      <div className="mb-2 text-body-bold text-default-font" id={`chips-${label}`}>{label}</div>
      <div role="radiogroup" aria-labelledby={`chips-${label}`} className="flex flex-wrap gap-2">
        {options.map((o) => (
          <button key={String(o.value)} type="button" role="radio" aria-checked={o.value === value} onClick={() => onChange(o.value)}
            className={cx('h-9 rounded-full border px-4 text-body transition-colors',
              o.value === value ? 'border-brand-600 bg-brand-50 text-brand-700 font-semibold' : 'border-neutral-border text-default-font hover:bg-neutral-100')}>
            {o.label}
          </button>))}
      </div>
    </div>
  );
}

function Setup({ topic, title, all, onStart }: { topic: string; title: string; all: QuizQuestion[]; onStart: (items: QuizQuestion[]) => void }) {
  const [f, setF] = useState<QuizFilter>(DEFAULT_FILTER);
  const [best, setBest] = useState<BestScore | null>(() => loadBest(topic));
  useEffect(() => { setBest(loadBest(topic)); }, [topic]);
  const available = useMemo(() => matching(all, f).length, [all, f]);
  const count = f.count > 0 ? Math.min(f.count, available) : available;
  const levelCount = (l: LevelSlug) => all.filter((q) => q.level === l).length;
  const multiple = all.filter((q) => q.type === 'multiple').length;

  return (
    <>
      <PageHeader title={`Trắc nghiệm ${title}`}
        subtitle={`${all.length} câu: ${all.length - multiple} câu chọn 1 đáp án, ${multiple} câu chọn nhiều đáp án đúng.`} />
      <Card className="space-y-6 p-5">
        <Chips label="Cấp độ" value={f.level} onChange={(level) => setF({ ...f, level })}
          options={[{ value: 'all', label: `Tất cả (${all.length})` }, ...LEVELS.map((l) => ({ value: l.slug, label: `${l.name} (${levelCount(l.slug)})` }))]} />
        <Chips label="Dạng câu" value={f.type} onChange={(type) => setF({ ...f, type })}
          options={[{ value: 'all', label: 'Tất cả' }, { value: 'single', label: 'Chọn 1' }, { value: 'multiple', label: 'Chọn nhiều' }]} />
        <Chips label="Số câu" value={f.count} onChange={(c) => setF({ ...f, count: c })}
          options={COUNTS.map((c) => ({ value: c, label: c === 0 ? 'Tất cả' : `${c} câu` }))} />
        <label className="flex items-center gap-2 text-body text-default-font">
          <input type="checkbox" checked={f.shuffle} onChange={(e) => setF({ ...f, shuffle: e.target.checked })} />
          Trộn thứ tự câu hỏi
        </label>
        <div className="flex flex-wrap items-center justify-between gap-3 border-t border-neutral-border pt-4">
          <div className="text-body text-subtext-color">
            {available === 0 ? 'Không có câu nào khớp bộ lọc.' : `Sẽ làm ${count} câu.`}
            {best && <> Điểm cao nhất: <strong className="text-default-font">{best.percent}%</strong> ({best.correct}/{best.total}).</>}
          </div>
          <Button variant="primary" size="lg" disabled={available === 0}
            onClick={() => onStart(pickQuestions(all, f))}>Bắt đầu</Button>
        </div>
      </Card>
    </>
  );
}

// ----------------------------------------------------------------- runner

const STATUS_STYLE: Record<OptionStatus, string> = {
  idle: 'border-neutral-border bg-surface-card hover:bg-neutral-100',
  selected: 'border-brand-600 bg-brand-50',
  correct: 'border-success-600 bg-success-50',
  wrong: 'border-error-600 bg-error-50',
  missed: 'border-success-600 border-dashed bg-surface-card',
};

function OptionRow({ index, text, kind, status, checked, disabled, onClick }: {
  index: number; text: string; kind: QuizType; status: OptionStatus; checked: boolean; disabled: boolean; onClick: () => void;
}) {
  const marker = status === 'correct' ? <IconCheck size={16} className="text-success-600" />
    : status === 'wrong' ? <IconX size={16} className="text-error-600" />
    : status === 'missed' ? <IconCheck size={16} className="text-success-600" /> : null;
  const note = status === 'correct' ? 'Đáp án đúng, bạn đã chọn' : status === 'wrong' ? 'Bạn chọn sai'
    : status === 'missed' ? 'Đáp án đúng, bạn chưa chọn' : null;
  return (
    <button type="button" role={kind === 'single' ? 'radio' : 'checkbox'} aria-checked={status === 'selected' || (checked && status !== 'idle' && status !== 'missed')}
      aria-disabled={disabled} onClick={disabled ? undefined : onClick}
      className={cx('flex w-full items-start gap-3 rounded-lg border p-3 text-left text-body transition-colors', STATUS_STYLE[status], disabled && 'cursor-default')}>
      <span aria-hidden className={cx('mt-0.5 grid h-6 w-6 shrink-0 place-items-center rounded-md border text-caption-bold',
        status === 'selected' ? 'border-brand-600 bg-brand-600 text-white' : 'border-neutral-border text-subtext-color')}>
        {LETTERS[index]}
      </span>
      <span className="min-w-0 flex-1 text-default-font"><InlineText text={text} /></span>
      {marker}
      {note && <span className="sr-only">{note}</span>}
    </button>
  );
}

function Runner({ items, onFinish, onQuit }: { items: QuizQuestion[]; onFinish: (a: Answers) => void; onQuit: () => void }) {
  const [index, setIndex] = useState(0);
  const [selected, setSelected] = useState<number[]>([]);
  const [checked, setChecked] = useState(false);
  const [answers, setAnswers] = useState<Answers>({});
  const q = items[index];
  const last = index === items.length - 1;
  const ok = checked && isCorrect(selected, q.answers);
  const done = Object.keys(answers).length;
  const correctSoFar = items.filter((x) => answers[x.id] && isCorrect(answers[x.id], x.answers)).length;

  const toggle = (i: number) => {
    if (checked) return;
    setSelected((cur) => q.type === 'single' ? [i] : cur.includes(i) ? cur.filter((x) => x !== i) : [...cur, i].sort((a, b) => a - b));
  };
  const check = () => {
    if (checked || selected.length === 0) return;
    setChecked(true);
    setAnswers((a) => ({ ...a, [q.id]: selected }));
  };
  const next = () => {
    if (!checked) return;
    if (last) { onFinish({ ...answers, [q.id]: selected }); return; }
    setIndex(index + 1); setSelected([]); setChecked(false);
  };

  useEffect(() => {
    const on = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.isContentEditable)) return;
      if (e.metaKey || e.ctrlKey || e.altKey) return;
      const k = e.key.toLowerCase();
      const idx = '1234'.includes(k) && k.length === 1 ? Number(k) - 1 : 'abcd'.includes(k) && k.length === 1 ? 'abcd'.indexOf(k) : -1;
      if (idx >= 0) { e.preventDefault(); toggle(idx); }
      else if (e.key === 'Enter') {
        if (t && (t.tagName === 'BUTTON' || t.tagName === 'A')) return; // nút đang focus tự xử lý Enter
        e.preventDefault(); if (checked) next(); else check();
      }
    };
    window.addEventListener('keydown', on);
    return () => window.removeEventListener('keydown', on);
  });

  return (
    <div>
      <div className="mb-4 flex items-center justify-between gap-3 text-caption text-tertiary-font">
        <span>Câu {index + 1}/{items.length}</span>
        <span>Đúng {correctSoFar}/{done}</span>
        <button type="button" onClick={onQuit} className="hover:text-default-font hover:underline">Thoát</button>
      </div>
      <ProgressBar value={index + (checked ? 1 : 0)} max={items.length} label="Tiến độ làm bài" />

      <Card className="mt-5 p-5" as="article">
        <div className="mb-3 flex flex-wrap items-center gap-2">
          <LevelBadge level={q.level} />
          <span className="rounded-md bg-neutral-100 px-2 py-0.5 text-caption-bold text-subtext-color">{TYPE_LABEL[q.type]}</span>
          <span className="text-caption text-tertiary-font">{q.subtopic}</span>
        </div>
        <MarkdownInline source={q.question} />
        {q.code && <div className="mt-3"><CodeBlock language={q.code.language} text={q.code.text} /></div>}

        <div role={q.type === 'single' ? 'radiogroup' : 'group'} aria-label={TYPE_LABEL[q.type]} className="mt-4 flex flex-col gap-2">
          {q.options.map((text, i) => (
            <OptionRow key={i} index={i} text={text} kind={q.type} checked={checked} disabled={checked}
              status={optionStatus(i, selected, q.answers, checked)} onClick={() => toggle(i)} />))}
        </div>

        {checked && (
          <div role="status" className={cx('mt-4 rounded-lg border border-l-4 p-4',
            ok ? 'border-neutral-border border-l-success-600 bg-subtle-background' : 'border-neutral-border border-l-error-600 bg-subtle-background')}>
            <div className="mb-2 flex items-center gap-2 text-body-bold text-default-font">
              {ok ? <IconCheck size={18} className="text-success-600" /> : <IconX size={18} className="text-error-600" />}
              {ok ? 'Chính xác' : `Chưa đúng. Đáp án: ${q.answers.map((a) => LETTERS[a]).join(', ')}`}
            </div>
            <MarkdownInline source={q.explanation} />
            {q.article && (
              <Link to={`/articles/${q.article.slug}`} target="_blank" rel="noopener"
                className="mt-3 inline-flex items-center gap-1 text-body-bold text-brand-700 hover:underline">
                <IconBook size={14} />Đọc bài: {q.article.title}
              </Link>)}
          </div>)}

        <div className="mt-5 flex items-center justify-between gap-3">
          <span className="hidden text-caption text-tertiary-font sm:inline">Phím tắt: 1–4 hoặc A–D để chọn, Enter để kiểm tra / câu tiếp</span>
          {!checked
            ? <Button variant="primary" disabled={selected.length === 0} onClick={check} className="ml-auto">Kiểm tra</Button>
            : <Button variant="primary" onClick={next} className="ml-auto">{last ? 'Xem kết quả' : 'Câu tiếp'}</Button>}
        </div>
      </Card>
    </div>
  );
}

// ----------------------------------------------------------------- result

/**
 * Lưu kết quả lên server (trang Hoạt động của người dùng trong khu Quản trị). Chỉ khi đã đăng nhập và có quyền làm
 * trắc nghiệm; khách làm như cũ, không lưu. Gửi một lần cho mỗi lần xem kết quả; lỗi mạng thì bỏ qua.
 */
function useSaveAttempt(topic: string, items: QuizQuestion[], correct: number, seconds: number) {
  const { user, can } = useAuth();
  const qc = useQueryClient();
  const sent = useRef(false);
  useEffect(() => {
    if (sent.current || !user || !can(P.QUIZ_TAKE) || items.length === 0) return;
    sent.current = true;
    const levels = new Set(items.map((q) => q.level));
    const level = levels.size === 1 ? items[0].level : null;
    api.saveQuizAttempt({ topic, level, total: items.length, correct, durationSeconds: Math.min(seconds, 86_400) })
      .then(() => { qc.invalidateQueries({ queryKey: ['dashboard'] }); qc.invalidateQueries({ queryKey: ['progress'] }); })
      .catch(() => { /* không chặn người học */ });
  }, [user, can, qc, topic, items, correct, seconds]);
}

const firstLine = (md: string) => plainText(md.split('\n').find((l) => l.trim() && !l.startsWith('```')) ?? md).trim();

function Result({ topic, items, answers, seconds, onRetryWrong, onRestart }: {
  topic: string; items: QuizQuestion[]; answers: Answers; seconds: number; onRetryWrong: (items: QuizQuestion[]) => void; onRestart: () => void;
}) {
  const wrong = items.filter((q) => !isCorrect(answers[q.id] ?? [], q.answers));
  const correct = items.length - wrong.length;
  useSaveAttempt(topic, items, correct, seconds);
  const score = percent(correct, items.length);
  const [best] = useState<BestScore | null>(() => saveBest(topic, { correct, total: items.length }));
  const verdict = score >= 80 ? 'Rất tốt' : score >= 60 ? 'Khá ổn' : 'Cần ôn thêm';

  return (
    <>
      <PageHeader title="Kết quả" subtitle={`${correct}/${items.length} câu đúng`} />
      <Card className="mb-6 p-5">
        <div className="flex flex-wrap items-end justify-between gap-4">
          <div>
            <div className="text-4xl font-semibold text-default-font" aria-label={`${score} phần trăm`}>{score}%</div>
            <div className="text-body text-subtext-color">{verdict}{best && best.total >= 10 && <> · điểm cao nhất {best.percent}%</>}</div>
          </div>
          <div className="flex flex-wrap gap-2">
            {wrong.length > 0 && <Button variant="primary" onClick={() => onRetryWrong(wrong)}><IconRepeat size={16} />Làm lại {wrong.length} câu sai</Button>}
            <Button onClick={onRestart}>Làm bài mới</Button>
            <LinkButton to={`/topics/${topic}`} variant="ghost">Về chủ đề</LinkButton>
          </div>
        </div>
      </Card>

      {wrong.length > 0 && (
        <section aria-labelledby="wrong">
          <h2 id="wrong" className="mb-3 text-section-header text-default-font">Các câu cần xem lại</h2>
          <div className="flex flex-col gap-3">
            {wrong.map((q) => (
              <details key={q.id} className="group rounded-xl border border-neutral-border bg-surface-card p-4">
                <summary className="cursor-pointer list-none">
                  <div className="mb-1 flex flex-wrap items-center gap-2 text-caption text-tertiary-font">
                    <span>{levelName(q.level)}</span><span>·</span><span>{TYPE_LABEL[q.type]}</span>
                  </div>
                  <span className="text-body-bold text-default-font">{firstLine(q.question)}</span>
                </summary>
                <div className="mt-3 space-y-2">
                  <MarkdownInline source={q.question} />
                  {q.code && <CodeBlock language={q.code.language} text={q.code.text} />}
                  <ul className="flex flex-col gap-2">
                    {q.options.map((text, i) => (
                      <li key={i}><OptionRow index={i} text={text} kind={q.type} checked disabled
                        status={optionStatus(i, answers[q.id] ?? [], q.answers, true)} onClick={() => undefined} /></li>))}
                  </ul>
                  <MarkdownInline source={q.explanation} />
                  {q.article && (
                    <Link to={`/articles/${q.article.slug}`} className="inline-flex items-center gap-1 text-body-bold text-brand-700 hover:underline">
                      <IconBook size={14} />Đọc bài: {q.article.title}
                    </Link>)}
                </div>
              </details>))}
          </div>
        </section>)}
      {wrong.length === 0 && <p className="text-body text-subtext-color">Bạn trả lời đúng toàn bộ. Thử cấp độ cao hơn hoặc dạng chọn nhiều.</p>}
    </>
  );
}
