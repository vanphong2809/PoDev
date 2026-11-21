import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import { useDebounced } from '../lib/hooks';
import { levelName, topicName } from '../lib/labels';
import { IconBook, IconHelp, IconSearch } from './icons';
import { Spinner, cx } from './ui';
import { InlineText } from './InlineText';

interface Hit { key: string; to: string; title: string; meta: string; kind: 'article' | 'question' }

export function CommandPalette({ open, onClose }: { open: boolean; onClose: () => void }) {
  const nav = useNavigate();
  const [q, setQ] = useState('');
  const [active, setActive] = useState(0);
  const input = useRef<HTMLInputElement>(null);
  const dq = useDebounced(q.trim(), 250);

  useEffect(() => { if (open) { setQ(''); setActive(0); setTimeout(() => input.current?.focus(), 0); } }, [open]);

  const res = useQuery({
    queryKey: ['search', dq],
    queryFn: ({ signal }) => api.search(dq, signal),
    enabled: open && dq.length >= 2,
    staleTime: 60_000,
  });

  const hits = useMemo<Hit[]>(() => [
    ...(res.data?.articles ?? []).map((a): Hit => ({ key: a.id, to: `/articles/${a.slug}`, title: a.title, meta: `${topicName(a.topic)} · ${levelName(a.level)}`, kind: 'article' })),
    ...(res.data?.questions ?? []).map((x): Hit => ({ key: x.id, to: `/questions/${x.id}`, title: x.title, meta: `${topicName(x.topic)} · ${levelName(x.level)}`, kind: 'question' })),
  ], [res.data]);

  useEffect(() => { setActive(0); }, [hits.length]);
  if (!open) return null;

  const go = (h: Hit) => { onClose(); nav(h.to); };
  const onKey = (e: KeyboardEvent) => {
    if (e.key === 'Escape') onClose();
    else if (e.key === 'ArrowDown') { e.preventDefault(); setActive((i) => Math.min(hits.length - 1, i + 1)); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); setActive((i) => Math.max(0, i - 1)); }
    else if (e.key === 'Enter' && hits[active]) go(hits[active]);
  };

  return (
    <div className="fixed inset-0 z-50 flex items-start justify-center bg-neutral-950/50 p-4 pt-[12vh]" onMouseDown={onClose}>
      <div role="dialog" aria-modal="true" aria-label="Tìm kiếm" onMouseDown={(e) => e.stopPropagation()} onKeyDown={onKey}
        className="w-full max-w-xl overflow-hidden rounded-xl border border-neutral-border bg-surface-card shadow-overlay">
        <div className="flex items-center gap-3 border-b border-neutral-border px-4">
          <IconSearch className="text-tertiary-font" />
          <input ref={input} value={q} onChange={(e) => setQ(e.target.value)} placeholder="Tìm bài viết hoặc câu hỏi…"
            aria-label="Từ khoá" className="h-14 flex-1 bg-transparent text-subheader text-default-font outline-none placeholder:text-tertiary-font" />
          {res.isFetching && <Spinner size={16} />}
        </div>
        <div className="max-h-[50vh] overflow-y-auto p-2">
          {dq.length < 2 && <p className="px-3 py-6 text-center text-body text-tertiary-font">Nhập ít nhất 2 ký tự.</p>}
          {res.isError && <p className="px-3 py-6 text-center text-body text-error-600">Không tìm được lúc này, thử lại sau.</p>}
          {dq.length >= 2 && !res.isFetching && !res.isError && hits.length === 0 && (
            <p className="px-3 py-6 text-center text-body text-tertiary-font">Không có kết quả cho “{dq}”.</p>
          )}
          {hits.map((h, i) => (
            <button key={h.key} onMouseEnter={() => setActive(i)} onClick={() => go(h)}
              className={cx('flex w-full items-center gap-3 rounded-md px-3 py-2 text-left', i === active ? 'bg-brand-50' : '')}>
              {h.kind === 'article' ? <IconBook className="shrink-0 text-brand-600" /> : <IconHelp className="shrink-0 text-brand-600" />}
              <span className="min-w-0 flex-1">
                <span className="block truncate text-body-bold text-default-font"><InlineText text={h.title} /></span>
                <span className="block text-caption text-tertiary-font">{h.kind === 'article' ? 'Bài viết' : 'Câu hỏi'} · {h.meta}</span>
              </span>
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}
