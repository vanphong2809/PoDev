import type { ReactNode } from 'react';
import { cx } from './ui';

/**
 * Chip lọc đúng thiết kế (Chip): h-8, rounded-full, viền neutral-border, nền default-background;
 * chọn = viền brand-200 + nền brand-50 + chữ brand-700 đậm. `small` = biến thể tag (h-6, rounded-md, nền neutral-100).
 */
export function FilterChip({ active, onClick, children, small }: { active: boolean; onClick: () => void; children: ReactNode; small?: boolean }) {
  return <button type="button" aria-pressed={active} onClick={onClick}
    className={cx('flex cursor-pointer items-center whitespace-nowrap border border-solid',
      small ? 'h-6 gap-1 rounded-md px-2 text-caption' : 'h-8 gap-1.5 rounded-full px-3 text-body',
      active
        ? (small ? 'border-brand-200 bg-brand-50 font-semibold text-brand-700 hover:bg-brand-100' : 'border-brand-200 bg-brand-50 text-body-bold text-brand-700 hover:bg-brand-100')
        : (small ? 'border-transparent bg-neutral-100 text-neutral-700 hover:bg-neutral-200' : 'border-neutral-border bg-default-background text-default-font hover:bg-neutral-100'))}>{children}</button>;
}

/** Hàng bộ lọc: nhãn w-20 (caption-bold, tertiary) + các chip, khoảng cách gap-2. */
export function FilterRow({ label, children }: { label: string; children: ReactNode }) {
  return <div className="flex w-full flex-wrap items-center gap-2">
    <span className="w-20 flex-none text-caption-bold text-tertiary-font">{label}</span>{children}
  </div>;
}

/** Nhãn phụ nằm cùng hàng (vd. THỜI GIAN ĐỌC, TRẠNG THÁI): w-24, cách trái 24px. */
export function FilterSubLabel({ children }: { children: ReactNode }) {
  return <span className="ml-6 w-24 flex-none text-caption-bold text-tertiary-font">{children}</span>;
}
