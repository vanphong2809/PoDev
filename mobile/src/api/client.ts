import { Platform } from 'react-native';
import * as SecureStore from 'expo-secure-store';
import type {
  ArticleDetail, ArticleSummary, AuthResponse, BookmarkItem, CreateMockRequest, Grade, GradeResult,
  MockResult, MockSessionSummary, MockSessionView, Page, ProblemDetail, ProgressSummary, QuestionDetail,
  QuestionSummary, ReviewQueue, SearchResult, TopicInfo, UserDto,
} from './types';

const BASE = (process.env.EXPO_PUBLIC_API_BASE ?? (Platform.OS === 'android' ? 'http://10.0.2.2:8080' : 'http://localhost:8080')).replace(/\/$/, '');
const REFRESH_KEY = 'iv_refresh';
const CLIENT_HEADERS = { 'X-Client-Type': 'mobile', 'Content-Type': 'application/json' };

export class ApiError extends Error {
  constructor(public status: number, message: string, public fields?: Record<string, string>) { super(message); }
}

type Listener = (user: UserDto | null) => void;

/** Access token ở bộ nhớ; refresh token (xoay vòng) ở SecureStore. Refresh single-flight. */
class Session {
  accessToken: string | null = null;
  private refreshing: Promise<AuthResponse | null> | null = null;
  private listeners = new Set<Listener>();

  subscribe(fn: Listener) { this.listeners.add(fn); return () => { this.listeners.delete(fn); }; }

  async set(res: AuthResponse | null) {
    this.accessToken = res?.accessToken ?? null;
    if (res?.refreshToken) await SecureStore.setItemAsync(REFRESH_KEY, res.refreshToken);
    if (!res) await SecureStore.deleteItemAsync(REFRESH_KEY);
    this.listeners.forEach((l) => l(res?.user ?? null));
  }

  refresh(): Promise<AuthResponse | null> {
    if (!this.refreshing) {
      this.refreshing = (async () => {
        try {
          const token = await SecureStore.getItemAsync(REFRESH_KEY);
          if (!token) return null;
          const r = await fetch(`${BASE}/api/auth/refresh`, { method: 'POST', headers: CLIENT_HEADERS, body: JSON.stringify({ refreshToken: token }) });
          if (!r.ok) { if (r.status === 401 || r.status === 400) await this.set(null); return null; }
          const body = (await r.json()) as AuthResponse;
          await this.set(body);
          return body;
        } catch { return null; } // lỗi mạng: giữ token, thử lại lần sau
        finally { this.refreshing = null; }
      })();
    }
    return this.refreshing;
  }
}
export const session = new Session();

async function parseError(r: Response): Promise<ApiError> {
  let p: ProblemDetail | undefined;
  try { p = (await r.json()) as ProblemDetail; } catch { /* body rỗng */ }
  return new ApiError(r.status, p?.detail || p?.title || `Lỗi ${r.status}`, p?.fields);
}

interface ReqOpts { method?: string; body?: unknown; query?: Record<string, unknown>; auth?: boolean; signal?: AbortSignal }

export async function request<T>(path: string, o: ReqOpts = {}): Promise<T> {
  const qs = Object.entries(o.query ?? {})
    .filter(([, v]) => v !== undefined && v !== null && v !== '')
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`).join('&');
  const url = `${BASE}${path}${qs ? `?${qs}` : ''}`;
  const doFetch = () => {
    const headers: Record<string, string> = { 'X-Client-Type': 'mobile' };
    if (o.body !== undefined) headers['Content-Type'] = 'application/json';
    if (session.accessToken) headers.Authorization = `Bearer ${session.accessToken}`;
    return fetch(url, { method: o.method ?? 'GET', headers, signal: o.signal, body: o.body !== undefined ? JSON.stringify(o.body) : undefined });
  };
  let r: Response;
  try { r = await doFetch(); } catch (e) {
    if ((e as Error)?.name === 'AbortError') throw e;
    throw new ApiError(0, 'Không kết nối được máy chủ. Kiểm tra mạng và địa chỉ API.');
  }
  if (r.status === 401 && o.auth !== false && !path.startsWith('/api/auth/') && (await session.refresh())) r = await doFetch();
  if (!r.ok) throw await parseError(r);
  if (r.status === 204) return undefined as T;
  return (await r.json()) as T;
}

const tz = () => Intl.DateTimeFormat().resolvedOptions().timeZone || 'Asia/Ho_Chi_Minh';

export const api = {
  async login(email: string, password: string) {
    const r = await request<AuthResponse>('/api/auth/login', { method: 'POST', body: { email, password }, auth: false });
    await session.set(r); return r;
  },
  async register(email: string, password: string, displayName: string) {
    const r = await request<AuthResponse>('/api/auth/register', { method: 'POST', body: { email, password, displayName }, auth: false });
    await session.set(r); return r;
  },
  async logout() {
    const token = await SecureStore.getItemAsync(REFRESH_KEY);
    try { if (token) await request<void>('/api/auth/logout', { method: 'POST', body: { refreshToken: token }, auth: false }); }
    catch { /* offline: vẫn xoá phiên cục bộ */ }
    finally { await session.set(null); }
  },
  restore: () => session.refresh(),

  topics: () => request<TopicInfo[]>('/api/topics'),
  articles: (q: { topic?: string; level?: string; q?: string; sort?: string; page?: number; size?: number }) => request<Page<ArticleSummary>>('/api/articles', { query: q }),
  article: (slug: string) => request<ArticleDetail>(`/api/articles/${encodeURIComponent(slug)}`),
  questions: (q: { topic?: string; level?: string; frequent?: boolean; q?: string; article?: string; sort?: string; page?: number; size?: number }) => request<Page<QuestionSummary>>('/api/questions', { query: q }),
  question: (id: string) => request<QuestionDetail>(`/api/questions/${encodeURIComponent(id)}`),
  search: (q: string, signal?: AbortSignal) => request<SearchResult>('/api/search', { query: { q }, signal }),

  reviewQueue: (q: { topic?: string; limit?: number; newLimit?: number }) => request<ReviewQueue>('/api/review/queue', { query: q }),
  grade: (questionId: string, grade: Grade, durationSeconds?: number) => request<GradeResult>(`/api/review/${encodeURIComponent(questionId)}`, { method: 'POST', body: { grade, durationSeconds } }),

  createMock: (b: CreateMockRequest) => request<MockSessionView>('/api/mock', { method: 'POST', body: b }),
  mockHistory: (limit = 10) => request<MockSessionSummary[]>('/api/mock', { query: { limit } }),
  mock: (id: string) => request<MockSessionView>(`/api/mock/${id}`),
  answerMock: (id: string, questionId: string, grade: Grade, durationSeconds?: number) => request<GradeResult>(`/api/mock/${id}/answers`, { method: 'POST', body: { questionId, grade, durationSeconds } }),
  finishMock: (id: string) => request<MockResult>(`/api/mock/${id}/finish`, { method: 'POST', body: {} }),

  progress: () => request<ProgressSummary>('/api/me/progress', { query: { tz: tz() } }),
  bookmarks: () => request<BookmarkItem[]>('/api/me/bookmarks'),
  addBookmark: (type: 'article' | 'question', id: string) => request<void>(`/api/me/bookmarks/${type}/${encodeURIComponent(id)}`, { method: 'PUT' }),
  removeBookmark: (type: 'article' | 'question', id: string) => request<void>(`/api/me/bookmarks/${type}/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  markRead: (slug: string) => request<void>(`/api/articles/${encodeURIComponent(slug)}/read`, { method: 'POST' }),
};
