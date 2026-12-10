/**
 * Hàm thuần cho Hỏi đáp AI theo bài viết (components/ArticleChat.tsx): lưu hội thoại theo từng bài trong
 * sessionStorage (đóng tab là mất, không lưu trên máy chủ), chọn lịch sử gửi kèm, nhớ model đã chọn.
 */
import type { ArticleChatHistoryItem, ArticleChatModel, ArticleChatSource } from '../api/types';

export const MAX_QUESTION = 2000;
/** Số tin gần nhất gửi kèm làm ngữ cảnh (backend cũng tự cắt theo app.article-chat.max-history). */
export const MAX_HISTORY = 12;
const MAX_STORED = 60;
const MODEL_KEY = 'iv.articleChat.model';
const SEARCH_KEY = 'iv.articleChat.webSearch';

export interface ChatMsg {
  role: 'user' | 'model';
  text: string;
  /** Tin báo lỗi: hiện cho người dùng nhưng không gửi làm ngữ cảnh. */
  error?: boolean;
  model?: string;
  requestedModel?: string;
  usedFallback?: boolean;
  webSearch?: boolean;
  sources?: ArticleChatSource[];
}

export const SUGGESTIONS = [
  'Tóm tắt bài này trong 5 ý chính',
  'Giải thích phần khó hiểu nhất của bài bằng ví dụ đơn giản',
  'Hỏi tôi một câu phỏng vấn dựa trên bài này',
  'Những lỗi hay gặp khi áp dụng nội dung bài vào dự án thật?',
];

export const storageKey = (slug: string) => `iv.articleChat.${slug}`;

export function loadMessages(slug: string, store: Pick<Storage, 'getItem'> | undefined = safeSession()): ChatMsg[] {
  try {
    const raw = store?.getItem(storageKey(slug));
    const v: unknown = raw ? JSON.parse(raw) : [];
    return Array.isArray(v) ? v.filter(isMsg) : [];
  } catch {
    return [];
  }
}

export function saveMessages(slug: string, msgs: ChatMsg[], store: Pick<Storage, 'setItem' | 'removeItem'> | undefined = safeSession()) {
  try {
    if (msgs.length === 0) store?.removeItem(storageKey(slug));
    else store?.setItem(storageKey(slug), JSON.stringify(msgs.slice(-MAX_STORED)));
  } catch { /* hết chỗ hoặc chế độ riêng tư: bỏ qua */ }
}

/** Lịch sử gửi kèm câu hỏi mới: bỏ tin lỗi, lấy {@link MAX_HISTORY} tin cuối, bắt đầu bằng tin của người dùng. */
export function toHistory(msgs: ChatMsg[], max = MAX_HISTORY): ArticleChatHistoryItem[] {
  const ok = msgs.filter((m) => !m.error && m.text.trim());
  const tail = ok.slice(-max);
  while (tail.length > 0 && tail[0].role !== 'user') tail.shift();
  return tail.map((m) => ({ role: m.role, text: m.text }));
}

/** Model dùng lần đầu: model đã nhớ (nếu còn trong danh sách) → mặc định của máy chủ → model đầu tiên. */
export function pickModel(models: ArticleChatModel[], defaultModel: string | null, remembered: string | null): string | null {
  if (remembered && models.some((m) => m.id === remembered)) return remembered;
  if (defaultModel && models.some((m) => m.id === defaultModel)) return defaultModel;
  return models[0]?.id ?? null;
}

export function modelLabel(models: ArticleChatModel[], id: string | undefined): string {
  return models.find((m) => m.id === id)?.label ?? id ?? '';
}

export const loadModel = () => safeLocal()?.getItem(MODEL_KEY) ?? null;
export const saveModel = (id: string) => { try { safeLocal()?.setItem(MODEL_KEY, id); } catch { /* ignore */ } };
export const loadWebSearch = () => safeLocal()?.getItem(SEARCH_KEY) === '1';
export const saveWebSearch = (on: boolean) => { try { safeLocal()?.setItem(SEARCH_KEY, on ? '1' : '0'); } catch { /* ignore */ } };

function isMsg(x: unknown): x is ChatMsg {
  const m = x as ChatMsg;
  return !!m && (m.role === 'user' || m.role === 'model') && typeof m.text === 'string';
}

function safeSession(): Storage | undefined {
  try { return typeof sessionStorage === 'undefined' ? undefined : sessionStorage; } catch { return undefined; }
}

function safeLocal(): Storage | undefined {
  try { return typeof localStorage === 'undefined' ? undefined : localStorage; } catch { return undefined; }
}
