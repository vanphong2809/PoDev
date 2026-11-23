import { useEffect } from 'react';
import { Link } from 'react-router-dom';
import type { Grade, GradePreview, QuestionDetail } from '../api/types';
import { formatInterval } from '../lib/labels';
import { CodeBlock } from './CodeBlock';
import { InlineText } from './InlineText';
import { Markdown } from './Markdown';
import { Button, cx } from './ui';

/** Callout "Lỗi hay gặp" (thiết kế Callout, type=pitfall). */
function PitfallCallout({ items }: { items: string[] }) {
  return (
    <div className="flex w-full items-start gap-3 rounded-lg border border-solid border-error-100 bg-error-50 px-4 py-3">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden className="mt-[3px] flex-none text-error-600">
        <path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3M12 9v4m0 4h.01" />
      </svg>
      <div className="flex min-w-0 grow shrink-0 basis-0 flex-col items-start gap-1">
        <span className="text-body-bold text-error-800">Lỗi hay gặp</span>
        {items.length === 1
          ? <span className="w-full text-body text-default-font"><InlineText text={items[0]} /></span>
          : <ul className="w-full list-disc space-y-1 pl-5 text-body text-default-font">{items.map((p) => <li key={p}><InlineText text={p} /></li>)}</ul>}
      </div>
    </div>
  );
}

const GRADE_UI: { grade: Grade; label: string; key: string; field: keyof GradePreview; box: string; text: string }[] = [
  { grade: 'FORGOT', label: 'Quên', key: '1', field: 'forgotSeconds', box: 'border-error-100 bg-error-50 hover:bg-error-100', text: 'text-error-800' },
  { grade: 'HARD', label: 'Mơ hồ', key: '2', field: 'hardSeconds', box: 'border-warning-100 bg-warning-50 hover:bg-warning-100', text: 'text-warning-800' },
  { grade: 'GOOD', label: 'Nhớ', key: '3', field: 'goodSeconds', box: 'border-info-100 bg-info-50 hover:bg-info-100', text: 'text-info-800' },
  { grade: 'EASY', label: 'Thành thạo', key: '4', field: 'easySeconds', box: 'border-success-100 bg-success-50 hover:bg-success-100', text: 'text-success-800' },
];

/** Hàng 4 nút tự chấm (thiết kế GradeButton): nhãn, khoảng ôn dự kiến, phím tắt 1–4 (bật bằng `hotkeys`). */
export function GradeButtonRow({ preview, onGrade, grading, hotkeys = true }: {
  preview?: GradePreview; onGrade: (g: Grade) => void; grading?: boolean; hotkeys?: boolean;
}) {
  useEffect(() => {
    if (!hotkeys) return;
    const on = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      if (t && (['INPUT', 'TEXTAREA', 'SELECT'].includes(t.tagName) || t.isContentEditable)) return;
      if (e.metaKey || e.ctrlKey || e.altKey || grading) return;
      const g = GRADE_UI.find((x) => x.key === e.key);
      if (g) { e.preventDefault(); onGrade(g.grade); }
    };
    window.addEventListener('keydown', on);
    return () => window.removeEventListener('keydown', on);
  }, [onGrade, grading, hotkeys]);

  return (
    <div className="grid w-full grid-cols-2 items-stretch gap-3 sm:flex">
      {GRADE_UI.map((g) => (
        <button key={g.grade} type="button" disabled={grading} onClick={(e) => { e.currentTarget.blur(); onGrade(g.grade); }}
          className={cx('flex min-w-[112px] cursor-pointer flex-col items-center justify-center gap-0.5 rounded-lg border border-solid px-4 py-3 disabled:opacity-50 sm:grow sm:basis-0', g.box)}>
          <span className={cx('text-body-bold', g.text)}>{g.label}</span>
          <span className="text-caption text-subtext-color">{preview ? formatInterval(preview[g.field]) : '—'}</span>
          <span className="mt-1 flex h-5 min-w-[20px] flex-none items-center justify-center rounded-sm border border-solid border-neutral-border bg-default-background px-1 text-caption text-subtext-color">{g.key}</span>
        </button>))}
    </div>
  );
}

/** Hộp tự chấm ở trang chi tiết câu hỏi. */
function GradeBox({ preview, onGrade, grading, resultMessage, onNext }: {
  preview?: GradePreview; onGrade?: (g: Grade) => void; grading?: boolean; resultMessage?: string | null; onNext?: () => void;
}) {
  if (!onGrade) return null;
  return (
    <div className="flex w-full flex-col items-start gap-3 rounded-xl border border-solid border-neutral-border bg-subtle-background px-6 py-5">
      <div className="flex w-full flex-wrap items-center justify-between gap-2">
        <span className="text-subheader text-default-font" role="status">{resultMessage ?? 'Bạn nhớ câu này đến mức nào?'}</span>
        {resultMessage && onNext && <Button size="sm" variant="primary" onClick={onNext}>Câu tiếp theo</Button>}
      </div>
      <GradeButtonRow preview={preview} onGrade={onGrade} grading={grading} />
    </div>
  );
}

/**
 * Nội dung câu hỏi khi đã hiện đáp án (thiết kế Web/Questions/Detail – đã hiện đáp án): hiện toàn bộ cùng lúc.
 * Trả lời ngắn → Giải thích chi tiết (+ code) → Lỗi hay gặp, Follow-up, bài chuyên sâu → Hộp tự chấm.
 */
export function QuestionAnswer({ q, preview, onGrade, grading, resultMessage, onNext }: {
  q: QuestionDetail; preview?: GradePreview; onGrade?: (g: Grade) => void; grading?: boolean; resultMessage?: string | null; onNext?: () => void;
}) {
  const hasDetail = !!q.detail?.trim() || !!q.code;
  const hasExtras = q.pitfalls.length > 0 || q.followups.length > 0 || !!q.article;
  return (
    <>
      {q.shortAnswer === null ? (
        <div className="flex w-full flex-col items-start gap-1 rounded-xl border border-solid border-neutral-border bg-subtle-background px-6 py-5">
          <span className="text-body-bold text-default-font">Bạn chưa được xem đáp án mẫu</span>
          <span className="text-body text-subtext-color">Vai trò của bạn chưa có chức năng "Xem đáp án mẫu". Hãy liên hệ quản trị viên nếu bạn cần dùng.</span>
        </div>
      ) : (
      <div className="flex w-full flex-col items-start gap-2 rounded-xl border border-solid border-brand-200 bg-brand-50 px-6 py-5">
        <span className="text-caption-bold uppercase text-brand-700">Trả lời ngắn ({q.estimatedSeconds} giây)</span>
        <div className="w-full"><Markdown source={q.shortAnswer} /></div>
      </div>
      )}

      {hasDetail && (
        <div className="flex w-full flex-col items-start gap-4">
          {q.detail?.trim() && <h2 className="text-article-h2 text-default-font mobile:text-header">Giải thích chi tiết</h2>}
          {q.detail?.trim() && <div className="w-full"><Markdown source={q.detail} /></div>}
          {q.code && <CodeBlock exact language={q.code.language} text={q.code.text} />}
        </div>)}

      {hasExtras && (
        <div className="flex w-full flex-col items-start gap-4">
          {q.pitfalls.length > 0 && <PitfallCallout items={q.pitfalls} />}
          {q.followups.length > 0 && (
            <div className="flex w-full flex-col items-start gap-2 rounded-xl border border-solid border-neutral-border bg-surface-card px-6 py-5">
              <span className="text-subheader text-default-font">Câu hỏi follow-up</span>
              {q.followups.map((f) => <span key={f} className="text-body text-default-font">• <InlineText text={f} /></span>)}
            </div>)}
          {q.article && (
            <Link to={`/articles/${q.article.slug}`}
              className="flex h-10 max-w-full items-center justify-center gap-2 rounded-md border border-solid border-neutral-border bg-default-background px-4 text-body-bold text-default-font hover:bg-neutral-100 active:bg-neutral-200">
              <span className="truncate">Đọc bài chuyên sâu: {q.article.title}</span>
            </Link>)}
        </div>)}

      <GradeBox preview={preview} onGrade={onGrade} grading={grading} resultMessage={resultMessage} onNext={onNext} />
    </>
  );
}
