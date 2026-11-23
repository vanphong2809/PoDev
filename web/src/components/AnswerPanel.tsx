import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import type { Grade, QuestionDetail } from '../api/types';
import { GRADES } from '../lib/labels';
import { CodeBlock } from './CodeBlock';
import { MarkdownInline } from './Markdown';
import { InlineText } from './InlineText';
import { Button, Card, cx } from './ui';
import { IconAlert, IconBook, IconMessage } from './icons';

/** Thứ tự lộ đáp án: 1 ngắn → 2 chi tiết → 3 code → 4 câu hỏi nối tiếp → 5 cạm bẫy. Bước trống được bỏ qua. */
export function stagesOf(q: QuestionDetail): number[] {
  const s = [1];
  if (q.detail?.trim()) s.push(2);
  if (q.code) s.push(3);
  if (q.followups.length) s.push(4);
  if (q.pitfalls.length) s.push(5);
  return s;
}
const NEXT_LABEL: Record<number, string> = { 2: 'Xem giải thích chi tiết', 3: 'Xem ví dụ code', 4: 'Câu hỏi nối tiếp', 5: 'Cạm bẫy thường gặp' };

interface Props {
  q: QuestionDetail;
  /** Có onGrade → hiện thanh tự chấm (Quên/Mơ hồ/Nhớ/Thành thạo) khi đã xem đáp án ngắn. */
  onGrade?: (g: Grade) => void;
  grading?: boolean;
  gradedLabel?: string | null;
  /** Bật phím tắt: Space/Enter = bước kế, 1–4 = chấm điểm. */
  hotkeys?: boolean;
  showArticleLink?: boolean;
  /** Mở sẵn đáp án ngắn (trang chi tiết tự vẽ khung "đáp án ẩn" theo thiết kế). */
  startRevealed?: boolean;
}

export function AnswerPanel({ q, onGrade, grading, gradedLabel, hotkeys, showArticleLink = true, startRevealed }: Props) {
  const stages = stagesOf(q);
  const [idx, setIdx] = useState(startRevealed ? 0 : -1); // -1: chưa hiện đáp án
  const stage = idx < 0 ? 0 : stages[idx];
  const last = idx >= stages.length - 1;

  const lastId = useRef(q.id);
  useEffect(() => { if (lastId.current !== q.id) { lastId.current = q.id; setIdx(startRevealed ? 0 : -1); } }, [q.id, startRevealed]);

  const advance = () => setIdx((i) => Math.min(stages.length - 1, i + 1));
  const showAll = () => setIdx(stages.length - 1);

  useEffect(() => {
    if (!hotkeys) return;
    const on = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA' || t.isContentEditable)) return;
      if (e.metaKey || e.ctrlKey || e.altKey) return;
      if (e.key === ' ' || e.key === 'Enter') {
        if (t && (t.tagName === 'BUTTON' || t.tagName === 'A')) return; // để nút đang focus tự xử lý
        e.preventDefault(); if (!last) advance();
      } else if (onGrade && idx >= 0 && !grading) {
        const g = GRADES.find((x) => x.key === e.key);
        if (g) { e.preventDefault(); onGrade(g.grade); }
      }
    };
    window.addEventListener('keydown', on);
    return () => window.removeEventListener('keydown', on);
  });

  if (idx < 0) {
    return (
      <Card className="flex flex-col items-center gap-3 p-8 text-center">
        <p className="text-body text-subtext-color">Hãy tự trả lời thành tiếng hoặc viết ra nháp trước, rồi mới xem đáp án.</p>
        <Button variant="primary" size="lg" onClick={advance}>Hiện đáp án</Button>
        {hotkeys && <p className="text-caption text-tertiary-font">Phím tắt: Space</p>}
      </Card>
    );
  }

  return (
    <div className="flex flex-col gap-4">
      <Card className="border-l-4 border-l-brand-500 p-5">
        <div className="mb-2 text-caption-bold uppercase tracking-wide text-tertiary-font">Trả lời ngắn</div>
        <MarkdownInline source={q.shortAnswer ?? ""} />
      </Card>

      {stage >= 2 && q.detail?.trim() && <Card className="p-5"><div className="mb-2 text-caption-bold uppercase tracking-wide text-tertiary-font">Giải thích chi tiết</div><MarkdownInline source={q.detail} /></Card>}
      {stage >= 3 && q.code && <CodeBlock language={q.code.language} text={q.code.text} />}
      {stage >= 4 && q.followups.length > 0 && (
        <Card className="p-5">
          <div className="mb-2 flex items-center gap-2 text-caption-bold uppercase tracking-wide text-tertiary-font"><IconMessage size={16} />Người phỏng vấn có thể hỏi tiếp</div>
          <ul className="list-disc space-y-1.5 pl-5 text-[15px] leading-[26px] text-default-font">{q.followups.map((f) => <li key={f}><InlineText text={f} /></li>)}</ul>
        </Card>
      )}
      {stage >= 5 && q.pitfalls.length > 0 && (
        <Card className="p-5">
          <div className="mb-2 flex items-center gap-2 text-caption-bold uppercase tracking-wide text-tertiary-font"><IconAlert size={16} className="text-warning-600" />Cạm bẫy thường gặp</div>
          <ul className="list-disc space-y-1.5 pl-5 text-[15px] leading-[26px] text-default-font">{q.pitfalls.map((f) => <li key={f}><InlineText text={f} /></li>)}</ul>
        </Card>
      )}

      {!last && (
        <div className="flex flex-wrap gap-2">
          <Button onClick={advance}>{NEXT_LABEL[stages[idx + 1]]}</Button>
          <Button variant="ghost" onClick={showAll}>Hiện tất cả</Button>
        </div>
      )}

      {showArticleLink && q.article && (
        <Link to={`/articles/${q.article.slug}`} className="inline-flex items-center gap-2 text-body-bold text-brand-700 hover:underline">
          <IconBook size={16} />Đọc bài chuyên sâu: {q.article.title}
        </Link>
      )}

      {onGrade && (
        <div className="sticky bottom-20 z-10 rounded-xl border border-neutral-border bg-surface-card p-3 shadow-lg md:bottom-4">
          <div className="mb-2 text-center text-caption text-tertiary-font">{gradedLabel ?? 'Bạn nhớ câu này đến đâu?'}</div>
          <div className="grid grid-cols-2 gap-2 md:grid-cols-4">
            {GRADES.map((g) => (
              <button key={g.grade} disabled={grading} onClick={() => onGrade(g.grade)}
                className={cx('flex flex-col items-center rounded-lg border border-neutral-border px-3 py-2 transition-colors hover:border-neutral-300 hover:bg-neutral-100 disabled:opacity-50')}>
                <span className="text-body-bold text-default-font">{g.label}</span>
                <span className="text-caption text-tertiary-font">{g.hint}</span>
                {hotkeys && <kbd className="mt-1 rounded border border-neutral-border px-1.5 text-caption text-tertiary-font">{g.key}</kbd>}
              </button>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
