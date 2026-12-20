import { useEffect, useRef, useState, type KeyboardEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, api } from '../api/client';
import type { ArticleChatModel } from '../api/types';
import {
  MAX_QUESTION, SUGGESTIONS, loadMessages, loadModel, loadWebSearch, modelLabel, pickModel, saveMessages, saveModel,
  saveWebSearch, toHistory, type ChatMsg,
} from '../lib/articleChat';
import { MarkdownInline } from './Markdown';
import { Button, Spinner, cx } from './ui';
import { IconLink, IconMessage, IconRefresh, IconX } from './icons';

/**
 * Hộp chat hỏi đáp AI theo bài đang đọc (docs/ARTICLE_CHAT.md). Chỉ gắn trong trang đọc bài (pages/ArticleDetail),
 * nên chỉ mở được khi đang đọc bài. AI nhận toàn văn bài ở máy chủ; trình duyệt chỉ gửi câu hỏi và lịch sử chat.
 */
export function ArticleChat({ slug, title }: { slug: string; title: string }) {
  const [open, setOpen] = useState(false);
  const [msgs, setMsgs] = useState<ChatMsg[]>(() => loadMessages(slug));
  const [text, setText] = useState('');
  const [model, setModel] = useState<string | null>(null);
  const [webSearch, setWebSearch] = useState(loadWebSearch);
  const [pending, setPending] = useState(false);
  const abort = useRef<AbortController | null>(null);
  const bottom = useRef<HTMLDivElement>(null);
  const input = useRef<HTMLTextAreaElement>(null);
  const qc = useQueryClient();

  const opts = useQuery({ queryKey: ['article-chat-options'], queryFn: api.articleChatOptions, enabled: open, staleTime: 60_000 });
  const models: ArticleChatModel[] = opts.data?.models ?? [];
  const [quota, setQuota] = useState<number | null>(null);
  const remaining = quota ?? opts.data?.quota.remaining ?? null;

  useEffect(() => {
    if (opts.data && model === null) setModel(pickModel(opts.data.models, opts.data.defaultModel, loadModel()));
  }, [opts.data, model]);
  useEffect(() => { saveMessages(slug, msgs); }, [slug, msgs]);
  useEffect(() => { if (open) bottom.current?.scrollIntoView({ block: 'end' }); }, [open, msgs.length, pending]);
  useEffect(() => { if (open) input.current?.focus(); }, [open]);
  useEffect(() => () => abort.current?.abort(), []);

  async function send(question: string) {
    const q = question.trim().slice(0, MAX_QUESTION);
    if (!q || pending) return;
    const history = toHistory(msgs);
    setMsgs((m) => [...m, { role: 'user', text: q }]);
    setText('');
    setPending(true);
    const ctl = new AbortController();
    abort.current = ctl;
    try {
      const r = await api.articleChatAsk(slug, { question: q, model, history, webSearch: webSearch && !!opts.data?.webSearchAvailable }, ctl.signal);
      setMsgs((m) => [...m, {
        role: 'model', text: r.answer, model: r.model, requestedModel: r.requestedModel, usedFallback: r.usedFallback,
        webSearch: r.webSearch, sources: r.sources,
      }]);
      setQuota(r.quota.remaining);
      qc.invalidateQueries({ queryKey: ['dashboard'] });
      qc.invalidateQueries({ queryKey: ['progress'] });
    } catch (e) {
      if (ctl.signal.aborted) return;
      const msg = e instanceof ApiError ? e.message : 'Không kết nối được máy chủ, vui lòng thử lại.';
      setMsgs((m) => [...m, { role: 'model', text: msg, error: true }]);
    } finally {
      if (abort.current === ctl) { abort.current = null; setPending(false); }
    }
  }

  function onKey(e: KeyboardEvent<HTMLTextAreaElement>) {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); send(text); }
  }

  function clear() {
    abort.current?.abort();
    abort.current = null;
    setPending(false);
    setMsgs([]);
  }

  // Esc đóng hộp chat.
  useEffect(() => {
    if (!open) return;
    const on = (e: globalThis.KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    window.addEventListener('keydown', on);
    return () => window.removeEventListener('keydown', on);
  }, [open]);

  if (!open) {
    return (
      <button type="button" onClick={() => setOpen(true)}
        className="fixed bottom-20 right-4 z-30 inline-flex items-center gap-2 rounded-full bg-brand-600 px-4 py-3 text-body-bold text-white shadow-lg transition-colors hover:bg-brand-700 md:bottom-6 md:right-6">
        <IconMessage size={18} />Hỏi AI về bài này
        {msgs.length > 0 && <span className="rounded-full bg-white/25 px-1.5 text-caption-bold">{Math.ceil(msgs.length / 2)}</span>}
      </button>
    );
  }

  const noKey = opts.data && models.length === 0;
  return (
    <section role="dialog" aria-label="Hỏi AI về bài viết"
      className="fixed inset-0 z-50 flex flex-col bg-default-background md:inset-auto md:bottom-6 md:right-6 md:h-[min(700px,calc(100vh-3rem))] md:w-[440px] md:rounded-xl md:border md:border-neutral-border md:shadow-2xl">
      <header className="flex items-start gap-2 border-b border-neutral-border px-4 py-3">
        <span aria-hidden className="mt-0.5 flex h-8 w-8 flex-none items-center justify-center rounded-full bg-brand-600 text-caption-bold text-white">AI</span>
        <div className="min-w-0 flex-1">
          <h2 className="text-body-bold text-default-font">Hỏi AI về bài viết</h2>
          <p className="truncate text-caption text-subtext-color" title={title}>{title}</p>
        </div>
        <button type="button" onClick={clear} disabled={msgs.length === 0 && !pending} title="Xoá hội thoại"
          className="rounded-md p-1.5 text-subtext-color hover:bg-neutral-100 hover:text-default-font disabled:opacity-40">
          <IconRefresh size={18} /><span className="sr-only">Xoá hội thoại</span>
        </button>
        <button type="button" onClick={() => setOpen(false)} title="Đóng (Esc)"
          className="rounded-md p-1.5 text-subtext-color hover:bg-neutral-100 hover:text-default-font">
          <IconX size={18} /><span className="sr-only">Đóng</span>
        </button>
      </header>

      <div className="flex flex-wrap items-center gap-2 border-b border-neutral-border px-4 py-2">
        <label htmlFor="article-chat-model" className="text-caption text-subtext-color">Model</label>
        <select id="article-chat-model" value={model ?? ''} disabled={!opts.data || models.length === 0}
          onChange={(e) => { setModel(e.target.value); saveModel(e.target.value); }}
          className="h-8 min-w-0 flex-1 rounded-md border border-neutral-border bg-default-background px-2 text-caption text-default-font outline-none focus:border-brand-600">
          {!opts.data && <option value="">Đang tải…</option>}
          {models.map((m) => <option key={m.id} value={m.id}>{m.label}{m.note ? ` — ${m.note}` : ''}</option>)}
        </select>
        {opts.data?.webSearchAvailable && (
          <label className="inline-flex items-center gap-1.5 text-caption text-default-font">
            <input type="checkbox" checked={webSearch} onChange={(e) => { setWebSearch(e.target.checked); saveWebSearch(e.target.checked); }} />
            Tra cứu web
          </label>
        )}
      </div>

      <div className="flex-1 overflow-y-auto px-4 py-4" aria-live="polite">
        {opts.isError && <p role="alert" className="mb-3 rounded-md bg-error-50 px-3 py-2 text-caption text-error-800">
          {opts.error instanceof ApiError ? opts.error.message : 'Không tải được danh sách model.'}</p>}
        {noKey && <p className="mb-3 text-caption text-subtext-color">Chưa có model AI nào được cấu hình.</p>}

        {msgs.length === 0 ? (
          <div className="flex flex-col gap-3">
            <p className="text-body text-subtext-color">
              AI đã đọc toàn bộ bài này. Hỏi bất cứ điều gì về nội dung bài — AI trả lời bám sát bài và ghi rõ phần
              <b className="text-default-font"> bổ sung ngoài bài</b> khi có.
            </p>
            <div className="flex flex-col gap-2">
              {SUGGESTIONS.map((s) => (
                <button key={s} type="button" onClick={() => send(s)} disabled={pending || !opts.data}
                  className="rounded-lg border border-neutral-border px-3 py-2 text-left text-body text-default-font hover:border-brand-500 hover:bg-brand-50 disabled:opacity-50">
                  {s}
                </button>
              ))}
            </div>
          </div>
        ) : (
          <div className="flex flex-col gap-3">
            {msgs.map((m, i) => <Bubble key={i} m={m} models={models} />)}
          </div>
        )}
        {pending && (
          <div className="mt-3 flex items-center gap-2 text-body text-subtext-color">
            <Spinner size={14} />AI đang đọc bài và trả lời…
          </div>
        )}
        <div ref={bottom} />
      </div>

      <form className="border-t border-neutral-border px-3 pb-[calc(env(safe-area-inset-bottom)+0.75rem)] pt-3 md:pb-3"
        onSubmit={(e) => { e.preventDefault(); send(text); }}>
        <label htmlFor="article-chat-input" className="sr-only">Câu hỏi về bài viết</label>
        <textarea id="article-chat-input" ref={input} rows={2} value={text} maxLength={MAX_QUESTION}
          onChange={(e) => setText(e.target.value)} onKeyDown={onKey}
          placeholder="Hỏi về bài này… (Enter để gửi, Shift+Enter xuống dòng)"
          className="max-h-40 w-full resize-none rounded-md border border-neutral-border bg-default-background px-3 py-2 text-body text-default-font outline-none focus:border-brand-600" />
        <div className="mt-2 flex items-center gap-2">
          <span className="text-caption text-tertiary-font">
            {remaining !== null ? `Còn ${remaining} lượt AI hôm nay` : ''}
          </span>
          <span className="ml-auto text-caption text-tertiary-font">{text.length}/{MAX_QUESTION}</span>
          <Button type="submit" variant="primary" size="sm" loading={pending}
            disabled={!text.trim() || !opts.data || models.length === 0 || remaining === 0}>Gửi</Button>
        </div>
      </form>
    </section>
  );
}

function Bubble({ m, models }: { m: ChatMsg; models: ArticleChatModel[] }) {
  if (m.role === 'user') {
    return (
      <div className="flex justify-end">
        <div className="max-w-[85%] whitespace-pre-wrap break-words rounded-lg bg-brand-600 px-3 py-2 text-body text-white">{m.text}</div>
      </div>
    );
  }
  if (m.error) {
    return <div role="alert" className="rounded-lg bg-error-50 px-3 py-2 text-body text-error-800">{m.text}</div>;
  }
  return (
    <div className="min-w-0 rounded-lg border border-neutral-border bg-subtle-background px-3 py-2">
      <div className="[&_.prose-iv]:!text-[14px] [&_.prose-iv]:!leading-6"><MarkdownInline source={m.text} /></div>
      {m.sources && m.sources.length > 0 && (
        <div className="mt-2 border-t border-neutral-border pt-2">
          <div className="mb-1 text-caption-bold text-subtext-color">Nguồn web</div>
          <ul className="flex flex-col gap-1">
            {m.sources.map((s) => (
              <li key={s.url} className="min-w-0">
                <a href={s.url} target="_blank" rel="noopener noreferrer"
                  className="inline-flex max-w-full items-center gap-1 text-caption text-brand-700 hover:underline">
                  <IconLink size={12} /><span className="truncate">{s.title}</span>
                </a>
              </li>
            ))}
          </ul>
        </div>
      )}
      {m.model && (
        <div className={cx('mt-1 text-caption text-tertiary-font')}>
          {modelLabel(models, m.model)}
          {m.usedFallback && ` · dùng dự phòng vì ${modelLabel(models, m.requestedModel)} đang bận`}
          {m.webSearch && ' · có tra cứu web'}
        </div>
      )}
    </div>
  );
}
