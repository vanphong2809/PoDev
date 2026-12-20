import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import { useDebounced } from '../lib/hooks';
import { levelName, topicName } from '../lib/labels';
import { IconBook, IconHelp, IconSearch, IconX } from './icons';
import { Spinner, cx } from './ui';
import { InlineText } from './InlineText';

interface Hit { key: string; to: string; title: string; meta: string; kind: 'article' | 'question' }

export function CommandPalette({ open, onClose }: { open: boolean; onClose: () => void }) {
  const nav = useNavigate();
  const [q, setQ] = useState('');
  const [active, setActive] = useState(0);
  const input = useRef<HTMLInputElement>(null);
  const list = useRef<HTMLDivElement>(null);
  const dq = useDebounced(q.trim(), 250);

  useEffect(() => {
    if (!open) return;
    setQ('');
    setActive(0);
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const frame = requestAnimationFrame(() => input.current?.focus());
    return () => {
      cancelAnimationFrame(frame);
      document.body.style.overflow = prevOverflow;
    };
  }, [open]);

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
  useEffect(() => {
    const el = list.current?.children[active] as HTMLElement | undefined;
    el?.scrollIntoView({ block: 'nearest' });
  }, [active]);

  if (!open) return null;

  const go = (h: Hit) => { onClose(); nav(h.to); };
  const onKey = (e: KeyboardEvent) => {
    if (e.key === 'Escape') onClose();
    else if (e.key === 'ArrowDown') { e.preventDefault(); setActive((i) => Math.min(Math.max(hits.length - 1, 0), i + 1)); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); setActive((i) => Math.max(0, i - 1)); }
    else if (e.key === 'Enter' && hits[active]) go(hits[active]);
  };

  return (
    <div className="fixed inset-0 z-50 flex items-start justify-center bg-black/50 p-4 pt-[12vh] backdrop-blur-[2px]" onMouseDown={onClose}>
      <div role="dialog" aria-modal="true" aria-label="Tìm kiếm" onMouseDown={(e) => e.stopPropagation()} onKeyDown={onKey}
        className="flex w-full max-w-xl flex-col overflow-hidden rounded-xl border border-neutral-border bg-surface-card shadow-overlay">
        <div className="flex items-center gap-3 border-b border-neutral-border px-4">
          <IconSearch size={18} className="shrink-0 text-tertiary-font" />
          <input ref={input} value={q} onChange={(e) => setQ(e.target.value)} placeholder="Tìm bài viết hoặc câu hỏi…"
            aria-label="Từ khoá" autoComplete="off" spellCheck={false}
            className="h-14 min-w-0 flex-1 bg-transparent text-body text-default-font outline-none focus-visible:outline-none placeholder:text-tertiary-font sm:text-subheader" />
          {res.isFetching && <Spinner size={16} />}
          {q && (
            <button type="button" onClick={() => { setQ(''); input.current?.focus(); }} aria-label="Xoá từ khoá"
              className="flex h-7 w-7 shrink-0 items-center justify-center rounded-md text-tertiary-font transition-colors hover:bg-neutral-100 hover:text-default-font">
              <IconX size={16} />
            </button>
          )}
          <button type="button" onClick={onClose} aria-label="Đóng tìm kiếm"
            className="flex h-6 shrink-0 items-center rounded-sm border border-neutral-border bg-subtle-background px-1.5 text-caption text-subtext-color transition-colors hover:bg-neutral-100 hover:text-default-font">
            Esc
          </button>
        </div>

        <div className="max-h-[50vh] overflow-y-auto p-2">
          {dq.length < 2 && (
            <p className="px-3 py-8 text-center text-body text-tertiary-font">Nhập ít nhất 2 ký tự để tìm bài viết hoặc câu hỏi.</p>
          )}
          {res.isError && (
            <p className="px-3 py-8 text-center text-body text-error-600">Không tìm được lúc này, thử lại sau.</p>
          )}
          {dq.length >= 2 && !res.isFetching && !res.isError && hits.length === 0 && (
            <p className="px-3 py-8 text-center text-body text-tertiary-font">Không có kết quả cho “{dq}”.</p>
          )}
          {hits.length > 0 && (
            <div ref={list} className="flex flex-col gap-0.5">
              {hits.map((h, i) => (
                <button key={h.key} type="button" onMouseEnter={() => setActive(i)} onClick={() => go(h)}
                  className={cx('flex w-full cursor-pointer items-center gap-3 rounded-lg px-3 py-2.5 text-left transition-colors',
                    i === active ? 'bg-brand-50' : 'hover:bg-neutral-100')}>
                  <span className={cx('flex h-8 w-8 shrink-0 items-center justify-center rounded-md',
                    i === active ? 'bg-brand-100 text-brand-700' : 'bg-subtle-background text-subtext-color')}>
                    {h.kind === 'article' ? <IconBook size={16} /> : <IconHelp size={16} />}
                  </span>
                  <span className="min-w-0 flex-1">
                    <span className="block truncate text-body-bold text-default-font"><InlineText text={h.title} /></span>
                    <span className="block truncate text-caption text-tertiary-font">{h.kind === 'article' ? 'Bài viết' : 'Câu hỏi'} · {h.meta}</span>
                  </span>
                </button>
              ))}
            </div>
          )}
        </div>

        <div className="flex items-center justify-between border-t border-neutral-border bg-subtle-background px-4 py-2 text-caption text-tertiary-font">
          <span>↑↓ Di chuyển · ↵ Mở · Esc Đóng</span>
          {dq.length >= 2 && !res.isFetching && !res.isError && <span>{hits.length} kết quả</span>}
        </div>
      </div>
    </div>
  );
}
