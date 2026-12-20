import { useEffect, useState, type ReactNode } from 'react';
import { LEVELS } from '../lib/labels';
import { useDebounced, useTopicOptions } from '../lib/hooks';
import { IconSearch } from './icons';
import { cx } from './ui';

export interface Filters { topic?: string; level?: string; q?: string; sort?: string; frequent?: boolean; readTime?: string; tag?: string; status?: string }

const selectCls = 'h-10 rounded-md border border-neutral-border bg-surface-card px-3 text-body text-default-font';

export function Chip({ active, onClick, children }: { active: boolean; onClick: () => void; children: ReactNode }) {
  return <button type="button" aria-pressed={active} onClick={onClick}
    className={cx('h-8 shrink-0 rounded-full border px-3 text-body transition-colors',
      active ? 'border-brand-600 bg-brand-600 text-white' : 'border-neutral-border bg-surface-card text-subtext-color hover:border-neutral-300')}>{children}</button>;
}

export function FilterBar({ value, onChange, sorts, showFrequent }: {
  value: Filters; onChange: (patch: Filters) => void; sorts: { value: string; label: string }[]; showFrequent?: boolean;
}) {
  const topics = useTopicOptions();
  const [text, setText] = useState(value.q ?? '');
  const dText = useDebounced(text, 350);
  useEffect(() => { if ((value.q ?? '') !== dText) onChange({ q: dText || undefined }); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [dText]);
  useEffect(() => { setText(value.q ?? ''); }, [value.q]);

  return (
    <div className="mb-5 flex flex-col gap-3">
      <div className="flex flex-col gap-3 md:flex-row">
        <label className="relative flex-1">
          <span className="sr-only">Tìm kiếm</span>
          <IconSearch size={16} className="absolute left-3 top-1/2 -translate-y-1/2 text-tertiary-font" />
          <input value={text} onChange={(e) => setText(e.target.value)} placeholder="Tìm theo tiêu đề…"
            className="h-10 w-full rounded-md border border-neutral-border bg-surface-card pl-9 pr-3 text-body text-default-font outline-none placeholder:text-tertiary-font focus:border-brand-600 focus:ring-2 focus:ring-brand-500/20" />
        </label>
        <select aria-label="Chủ đề" className={selectCls} value={value.topic ?? ''} onChange={(e) => onChange({ topic: e.target.value || undefined })}>
          <option value="">Tất cả chủ đề</option>
          {topics.map((t) => <option key={t.slug} value={t.slug}>{t.name}</option>)}
        </select>
        <select aria-label="Sắp xếp" className={selectCls} value={value.sort ?? sorts[0].value} onChange={(e) => onChange({ sort: e.target.value })}>
          {sorts.map((s) => <option key={s.value} value={s.value}>{s.label}</option>)}
        </select>
      </div>
      <div className="-mx-4 flex gap-2 overflow-x-auto px-4 md:mx-0 md:flex-wrap md:px-0" role="group" aria-label="Cấp độ">
        <Chip active={!value.level} onClick={() => onChange({ level: undefined })}>Mọi cấp độ</Chip>
        {LEVELS.map((l) => <Chip key={l.slug} active={value.level === l.slug} onClick={() => onChange({ level: l.slug })}>{l.name}</Chip>)}
        {showFrequent && <Chip active={!!value.frequent} onClick={() => onChange({ frequent: !value.frequent || undefined })}>Hay hỏi</Chip>}
      </div>
    </div>
  );
}
