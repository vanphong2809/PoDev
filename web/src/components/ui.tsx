import { forwardRef, type ButtonHTMLAttributes, type ReactNode } from 'react';
import { Link, type LinkProps } from 'react-router-dom';
import type { LevelSlug, Mastery } from '../api/types';
import { levelName, MASTERY_LABEL } from '../lib/labels';
import { ApiError } from '../api/client';
import { IconAlert, IconRefresh } from './icons';

export const cx = (...a: (string | false | null | undefined)[]) => a.filter(Boolean).join(' ');

type Variant = 'primary' | 'secondary' | 'ghost' | 'danger';
const VARIANT: Record<Variant, string> = {
  primary: 'bg-brand-600 text-white hover:bg-brand-700 active:bg-brand-800',
  secondary: 'bg-default-background text-default-font border border-neutral-border hover:bg-neutral-100 active:bg-neutral-200',
  ghost: 'bg-transparent text-default-font hover:bg-neutral-100 active:bg-neutral-200',
  danger: 'bg-error-600 text-white hover:opacity-90 dark:text-neutral-0',
};
const SIZE = { sm: 'h-8 gap-1.5 px-3 text-body-bold', md: 'h-10 px-4 text-body-bold', lg: 'h-12 px-6 text-body-bold' };

interface BtnProps extends ButtonHTMLAttributes<HTMLButtonElement> { variant?: Variant; size?: keyof typeof SIZE; loading?: boolean }
export const Button = forwardRef<HTMLButtonElement, BtnProps>(function Button(
  { variant = 'secondary', size = 'md', loading, className, disabled, children, ...rest }, ref) {
  return (
    <button ref={ref} disabled={disabled || loading}
      className={cx('inline-flex items-center justify-center gap-2 rounded-md transition-colors select-none',
        'disabled:opacity-50 disabled:pointer-events-none', VARIANT[variant], SIZE[size], className)} {...rest}>
      {loading && <Spinner size={14} />}{children}
    </button>
  );
});

export function LinkButton({ variant = 'secondary', size = 'md', className, ...rest }: LinkProps & { variant?: Variant; size?: keyof typeof SIZE }) {
  return <Link className={cx('inline-flex items-center justify-center gap-2 rounded-md transition-colors',
    VARIANT[variant], SIZE[size], className)} {...rest} />;
}

export function Spinner({ size = 20 }: { size?: number }) {
  return <svg width={size} height={size} viewBox="0 0 24 24" className="animate-spin" role="status" aria-label="Đang tải">
    <circle cx="12" cy="12" r="9" fill="none" stroke="currentColor" strokeOpacity=".25" strokeWidth="3" />
    <path d="M21 12a9 9 0 00-9-9" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" />
  </svg>;
}

export function Card({ className, children, as: Tag = 'div' }: { className?: string; children: ReactNode; as?: 'div' | 'section' | 'article' }) {
  return <Tag className={cx('rounded-xl border border-neutral-border bg-surface-card shadow-sm', className)}>{children}</Tag>;
}

/** DifficultyBadge (thiết kế): h-6, rounded-full, px-2.5, chấm 6px; Trung cấp dùng màu info (xanh dương). */
const LEVEL_TONE: Record<LevelSlug, { box: string; dot: string; text: string }> = {
  basic: { box: 'bg-success-100', dot: 'bg-success-600', text: 'text-success-800' },
  intermediate: { box: 'bg-info-100', dot: 'bg-info-600', text: 'text-info-800' },
  advanced: { box: 'bg-warning-100', dot: 'bg-warning-600', text: 'text-warning-800' },
  expert: { box: 'bg-error-100', dot: 'bg-error-600', text: 'text-error-800' },
};
export function LevelBadge({ level }: { level: LevelSlug }) {
  const t = LEVEL_TONE[level];
  return <span className={cx('inline-flex h-6 items-center gap-1.5 rounded-full px-2.5', t.box)}>
    <span aria-hidden className={cx('h-1.5 w-1.5 flex-none rounded-full', t.dot)} />
    <span className={cx('whitespace-nowrap text-caption-bold', t.text)}>{levelName(level)}</span>
  </span>;
}
export function Tag({ children, tone = 'neutral' }: { children: ReactNode; tone?: 'neutral' | 'brand' }) {
  return <span className={cx('inline-flex items-center rounded-md px-2 py-0.5 text-caption',
    tone === 'brand' ? 'bg-brand-50 text-brand-700' : 'bg-neutral-100 text-subtext-color')}>{children}</span>;
}
/** StatusBadge (thiết kế): h-6, rounded-md, viền; vòng tròn rỗng 12px + nhãn caption-bold. */
const MASTERY_BOX: Record<Mastery, string> = {
  NEW: 'border-neutral-border bg-default-background',
  LEARNING: 'border-warning-100 bg-warning-50',
  MASTERED: 'border-success-100 bg-success-50',
};
const MASTERY_ICON: Record<Mastery, string> = { NEW: 'text-neutral-600', LEARNING: 'text-warning-600', MASTERED: 'text-success-600' };
const MASTERY_TEXT: Record<Mastery, string> = { NEW: 'text-neutral-700', LEARNING: 'text-warning-800', MASTERED: 'text-success-800' };
export function MasteryBadge({ mastery }: { mastery: Mastery }) {
  return <span className={cx('flex h-6 items-center gap-1 rounded-md border border-solid px-2', MASTERY_BOX[mastery])}>
    <svg width="12" height="12" viewBox="0 0 24 24" aria-hidden className={MASTERY_ICON[mastery]}><ellipse cx="12" cy="12" rx="9" ry="9" fill="none" stroke="currentColor" strokeWidth="2.5" /></svg>
    <span className={cx('whitespace-nowrap text-caption-bold', MASTERY_TEXT[mastery])}>{MASTERY_LABEL[mastery]}</span>
  </span>;
}

export function ProgressBar({ value, max = 100, label }: { value: number; max?: number; label?: string }) {
  const pct = max > 0 ? Math.min(100, Math.max(0, (value / max) * 100)) : 0;
  return <div role="progressbar" aria-valuenow={Math.round(pct)} aria-valuemin={0} aria-valuemax={100} aria-label={label}
    className="h-2 w-full overflow-hidden rounded-full bg-neutral-200">
    <div className="h-full rounded-full bg-brand-600 transition-[width] duration-300" style={{ width: `${pct}%` }} />
  </div>;
}

/** Vòng tiến độ tròn (0–100) với nhãn ở giữa. */
export function ProgressRing({ value, size = 64, label }: { value: number; size?: number; label?: string }) {
  const pct = Math.min(100, Math.max(0, value));
  const stroke = 7;
  const r = (size - stroke) / 2;
  const c = 2 * Math.PI * r;
  return <div className="relative grid place-items-center" style={{ width: size, height: size }} role="img" aria-label={`${label ?? 'Tiến độ'} ${Math.round(pct)}%`}>
    <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`} className="-rotate-90" aria-hidden>
      <circle cx={size / 2} cy={size / 2} r={r} fill="none" strokeWidth={stroke} className="stroke-neutral-200" />
      <circle cx={size / 2} cy={size / 2} r={r} fill="none" strokeWidth={stroke} strokeLinecap="round" className="stroke-brand-600 transition-[stroke-dashoffset] duration-300"
        strokeDasharray={c} strokeDashoffset={c * (1 - pct / 100)} />
    </svg>
    <span className="absolute text-body-bold text-default-font">{Math.round(pct)}%</span>
  </div>;
}

export function Skeleton({ className }: { className?: string }) {
  return <div aria-hidden className={cx('animate-pulse rounded-md bg-neutral-200', className)} />;
}
export function ListSkeleton({ rows = 4 }: { rows?: number }) {
  return <div className="flex flex-col gap-3" aria-busy="true">{Array.from({ length: rows }, (_, i) =>
    <Skeleton key={i} className="h-24 w-full rounded-xl" />)}</div>;
}

export function EmptyState({ title, hint, action }: { title: string; hint?: string; action?: ReactNode }) {
  return <div className="flex flex-col items-center gap-2 rounded-xl border border-dashed border-neutral-300 px-6 py-14 text-center">
    <div className="text-subheader text-default-font">{title}</div>
    {hint && <p className="max-w-md text-body text-subtext-color">{hint}</p>}
    {action && <div className="mt-3">{action}</div>}
  </div>;
}

export function ErrorState({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const msg = error instanceof ApiError ? error.message : 'Không kết nối được máy chủ. Kiểm tra mạng và thử lại.';
  return <div role="alert" className="flex flex-col items-center gap-3 rounded-xl border border-error-100 bg-error-50 px-6 py-12 text-center">
    <IconAlert size={28} className="text-error-600" />
    <div className="text-subheader text-error-800">Đã có lỗi xảy ra</div>
    <p className="max-w-md text-body text-error-800">{msg}</p>
    {onRetry && <Button onClick={onRetry}><IconRefresh size={16} />Thử lại</Button>}
  </div>;
}

export function PageHeader({ title, subtitle, actions, className }: { title: string; subtitle?: string; actions?: ReactNode; className?: string }) {
  return <div className={cx('flex w-full flex-wrap items-end justify-between gap-3', className ?? 'mb-6')}>
    <div className="flex flex-col items-start gap-1">
      <h1 className="text-heading-1 text-default-font mobile:text-header">{title}</h1>
      {subtitle && <p className="text-body text-subtext-color">{subtitle}</p>}
    </div>
    {actions}
  </div>;
}

export function Pagination({ page, totalPages, onPage }: { page: number; totalPages: number; onPage: (p: number) => void }) {
  if (totalPages <= 1) return null;
  return <nav className="mt-6 flex items-center justify-center gap-3" aria-label="Phân trang">
    <Button size="sm" disabled={page <= 0} onClick={() => onPage(page - 1)}>Trước</Button>
    <span className="text-body text-subtext-color">Trang {page + 1} / {totalPages}</span>
    <Button size="sm" disabled={page >= totalPages - 1} onClick={() => onPage(page + 1)}>Sau</Button>
  </nav>;
}

/** Hiển thị loading / error / empty / data theo trạng thái của react-query. */
export function Async<T>({ q, children, empty, rows }: {
  q: { isLoading: boolean; isError: boolean; error: unknown; data: T | undefined; refetch: () => unknown };
  children: (data: T) => ReactNode; empty?: (data: T) => ReactNode | null; rows?: number;
}) {
  if (q.isLoading) return <ListSkeleton rows={rows} />;
  if (q.isError) return <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  if (q.data === undefined) return null;
  const e = empty?.(q.data);
  return <>{e ?? children(q.data)}</>;
}
