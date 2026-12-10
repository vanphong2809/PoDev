import type {
  ArticleDetail, ArticleSummary, AuthResponse, BookmarkItem, CreateMockRequest, Grade, GradeResult,
  DashboardData, AttemptHistoryItem, ExamAnswers, ExamAttemptView, ExamResultData, ExamSummary, GradePreview, ReviewSessionData, QuestionPosition, TagCount, MockResult, TopicHubData, MockSessionSummary, MockSessionView, Page, ProblemDetail, ProgressSummary, QuestionDetail,
  QuestionSummary, QuizQuestion, ReviewQueue, SearchResult, TopicInfo, UserDto,
  TutorQuota, TutorSessionSummary, TutorSessionView,
  AdminAiSettings, AdminAuditRow, AdminContentStatus, AdminReportRow, AdminStats, AdminUserRow,
  MyPermissions, PermissionMatrix, RoleInfo,
  ActivityItem, AdminUserDetail, AdminUserOverview, QuizAttemptRequest,
  ArticleChatAskRequest, ArticleChatOptions, ArticleChatReply,
} from './types';

const BASE = (import.meta.env.VITE_API_BASE ?? '').replace(/\/$/, '');

export class ApiError extends Error {
  constructor(public status: number, message: string, public fields?: Record<string, string>) {
    super(message);
  }
}

type TokenListener = (token: string | null, user: UserDto | null) => void;

/**
 * Giữ access token trong bộ nhớ (không localStorage). Khi nhận 401 sẽ refresh một lần (single-flight)
 * bằng cookie HttpOnly rồi thử lại request.
 */
class Session {
  accessToken: string | null = null;
  private refreshing: Promise<AuthResponse | null> | null = null;
  private listeners = new Set<TokenListener>();

  subscribe(fn: TokenListener) {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }
  set(res: AuthResponse | null) {
    this.accessToken = res?.accessToken ?? null;
    this.listeners.forEach((l) => l(this.accessToken, res?.user ?? null));
  }
  refresh(): Promise<AuthResponse | null> {
    if (!this.refreshing) {
      this.refreshing = (async () => {
        try {
          const r = await fetch(`${BASE}/api/auth/refresh`, {
            method: 'POST', credentials: 'include',
            headers: { 'Content-Type': 'application/json' }, body: '{}',
          });
          if (!r.ok) { this.set(null); return null; }
          const body = (await r.json()) as AuthResponse;
          this.set(body);
          return body;
        } catch {
          return null; // lỗi mạng: không đăng xuất, để lần sau thử lại
        } finally {
          this.refreshing = null;
        }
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

interface ReqOpts { method?: string; body?: unknown; query?: Record<string, unknown>; auth?: boolean; signal?: AbortSignal; headers?: Record<string, string> }

export async function request<T>(path: string, o: ReqOpts = {}): Promise<T> {
  const qs = new URLSearchParams();
  for (const [k, v] of Object.entries(o.query ?? {})) if (v !== undefined && v !== null && v !== '') qs.set(k, String(v));
  const url = `${BASE}${path}${qs.size ? `?${qs}` : ''}`;

  const doFetch = () => {
    const headers: Record<string, string> = { ...o.headers };
    if (o.body !== undefined) headers['Content-Type'] = 'application/json';
    if (session.accessToken) headers.Authorization = `Bearer ${session.accessToken}`;
    return fetch(url, {
      method: o.method ?? 'GET', headers, credentials: 'include', signal: o.signal,
      body: o.body !== undefined ? JSON.stringify(o.body) : undefined,
    });
  };

  let r = await doFetch();
  if (r.status === 401 && o.auth !== false && !path.startsWith('/api/auth/')) {
    const fresh = await session.refresh();
    if (fresh) r = await doFetch();
  }
  if (!r.ok) throw await parseError(r);
  if (r.status === 204) return undefined as T;
  return (await r.json()) as T;
}

const tz = () => Intl.DateTimeFormat().resolvedOptions().timeZone || 'Asia/Ho_Chi_Minh';

export const api = {
  // auth
  async login(email: string, password: string) {
    const r = await request<AuthResponse>('/api/auth/login', { method: 'POST', body: { email, password }, auth: false });
    session.set(r); return r;
  },
  async register(email: string, password: string, displayName: string) {
    const r = await request<AuthResponse>('/api/auth/register', { method: 'POST', body: { email, password, displayName }, auth: false });
    session.set(r); return r;
  },
  async logout() {
    try { await request<void>('/api/auth/logout', { method: 'POST', body: {}, auth: false }); } finally { session.set(null); }
  },
  restore: () => session.refresh(),

  // Quản trị
  // Phân quyền
  permissions: () => request<MyPermissions>('/api/permissions'),
  adminMatrix: () => request<PermissionMatrix>('/api/admin/permission-matrix'),
  adminRoles: () => request<RoleInfo[]>('/api/admin/roles'),
  adminUpdateRolePermissions: (code: string, version: number, add: string[], remove: string[]) =>
    request<RoleInfo>(`/api/admin/roles/${encodeURIComponent(code)}/permissions`, { method: 'PUT', body: { version, add, remove } }),
  adminCreateRole: (name: string, description: string, copyFrom: string | null) =>
    request<RoleInfo>('/api/admin/roles', { method: 'POST', body: { name, description, copyFrom } }),
  adminUpdateRole: (code: string, version: number, name: string, description: string) =>
    request<RoleInfo>(`/api/admin/roles/${encodeURIComponent(code)}`, { method: 'PATCH', body: { version, name, description } }),
  adminDeleteRole: (code: string) => request<void>(`/api/admin/roles/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  // Hoạt động của một người dùng
  adminUserDetail: (id: string) => request<AdminUserDetail>(`/api/admin/users/${id}`),
  adminUserOverview: (id: string) => request<AdminUserOverview>(`/api/admin/users/${id}/overview`),
  adminUserActivity: (id: string, type: string | null, page = 0) =>
    request<Page<ActivityItem>>(`/api/admin/users/${id}/activity`, { query: { type, page, size: 20 } }),
  saveQuizAttempt: (b: QuizAttemptRequest) => request<void>('/api/quizzes/attempts', { method: 'POST', body: b }),

  adminStats: () => request<AdminStats>('/api/admin/stats'),
  adminUsers: (q: { q?: string; role?: string; locked?: boolean; page?: number; size?: number }) =>
    request<Page<AdminUserRow>>('/api/admin/users', { query: q }),
  adminLock: (id: string, reason: string) => request<AdminUserRow>(`/api/admin/users/${id}/lock`, { method: 'POST', body: { reason } }),
  adminUnlock: (id: string) => request<AdminUserRow>(`/api/admin/users/${id}/unlock`, { method: 'POST', body: {} }),
  adminResetQuota: (id: string) => request<AdminUserRow>(`/api/admin/users/${id}/reset-ai-quota`, { method: 'POST', body: {} }),
  adminSetRole: (id: string, role: string) => request<AdminUserRow>(`/api/admin/users/${id}/role`, { method: 'PUT', body: { role } }),
  adminContent: () => request<AdminContentStatus>('/api/admin/content'),
  adminReloadContent: () => request<AdminContentStatus>('/api/admin/content/reload', { method: 'POST', body: {} }),
  adminReports: (status: string, page = 0) => request<Page<AdminReportRow>>('/api/admin/tutor-reports', { query: { status, page } }),
  adminResolveReport: (id: string, status: 'RESOLVED' | 'DISMISSED', note: string) =>
    request<void>(`/api/admin/tutor-reports/${id}/resolve`, { method: 'POST', body: { status, note } }),
  adminAiSettings: () => request<AdminAiSettings>('/api/admin/settings/ai'),
  adminUpdateAiSettings: (enabled: boolean, dailyLimit: number) =>
    request<AdminAiSettings>('/api/admin/settings/ai', { method: 'PUT', body: { enabled, dailyLimit } }),
  adminAudit: (page = 0) => request<Page<AdminAuditRow>>('/api/admin/audit', { query: { page } }),

  // Ôn tập với AI
  tutorStart: () => request<TutorSessionView>('/api/tutor/sessions', { method: 'POST', body: {} }),
  tutorSessions: () => request<TutorSessionSummary[]>('/api/tutor/sessions', { query: { limit: 10 } }),
  tutorSession: (id: string) => request<TutorSessionView>(`/api/tutor/sessions/${id}`),
  tutorAnswer: (id: string, text: string, inputMode: 'TEXT' | 'VOICE') =>
    request<TutorSessionView>(`/api/tutor/sessions/${id}/answer`, { method: 'POST', body: { text, inputMode } }),
  tutorDontKnow: (id: string) => request<TutorSessionView>(`/api/tutor/sessions/${id}/dont-know`, { method: 'POST', body: {} }),
  tutorSkip: (id: string) => request<TutorSessionView>(`/api/tutor/sessions/${id}/skip`, { method: 'POST', body: {} }),
  tutorNext: (id: string) => request<TutorSessionView>(`/api/tutor/sessions/${id}/next`, { method: 'POST', body: {} }),
  tutorEnd: (id: string) => request<TutorSessionView>(`/api/tutor/sessions/${id}/end`, { method: 'POST', body: {} }),
  tutorReport: (questionId: string, reason: string) =>
    request<void>(`/api/tutor/questions/${questionId}/report`, { method: 'POST', body: { reason } }),
  tutorQuota: () => request<TutorQuota>('/api/tutor/quota'),

  // Hỏi đáp AI theo bài viết
  articleChatOptions: () => request<ArticleChatOptions>('/api/article-chat/options'),
  articleChatAsk: (slug: string, body: ArticleChatAskRequest, signal?: AbortSignal) =>
    request<ArticleChatReply>(`/api/articles/${encodeURIComponent(slug)}/chat`, { method: 'POST', body, signal }),

  // content
  exams: () => request<ExamSummary[]>('/api/exams'),
  startExam: (examId: string) => request<ExamAttemptView>(`/api/exams/${encodeURIComponent(examId)}/attempts`, { method: 'POST', body: {} }),
  examAttempt: (id: string) => request<ExamAttemptView>(`/api/exam-attempts/${id}`),
  saveExamAnswers: (id: string, answers: ExamAnswers) => request<void>(`/api/exam-attempts/${id}/answers`, { method: 'PUT', body: { answers } }),
  submitExam: (id: string, answers: ExamAnswers) => request<ExamResultData>(`/api/exam-attempts/${id}/submit`, { method: 'POST', body: { answers } }),
  examResult: (id: string) => request<ExamResultData>(`/api/exam-attempts/${id}/result`),
  examHistory: () => request<AttemptHistoryItem[]>('/api/exam-attempts', { query: { limit: 20 } }),
  topics: () => request<TopicInfo[]>('/api/topics'),
  topicHub: (slug: string) => request<TopicHubData>(`/api/topics/${encodeURIComponent(slug)}/hub`),
  articles: (q: { topic?: string; level?: string; q?: string; readTime?: string; tag?: string; sort?: string; page?: number; size?: number }) =>
    request<Page<ArticleSummary>>('/api/articles', { query: q }),
  articleTags: (topic?: string) => request<TagCount[]>('/api/articles/tags', { query: { topic, limit: 12 } }),
  article: (slug: string) => request<ArticleDetail>(`/api/articles/${encodeURIComponent(slug)}`),
  questions: (q: { topic?: string; level?: string; frequent?: boolean; q?: string; article?: string; status?: string; sort?: string; page?: number; size?: number }) =>
    request<Page<QuestionSummary>>('/api/questions', { query: q }),
  questionPosition: (id: string) => request<QuestionPosition>(`/api/questions/${encodeURIComponent(id)}/position`),
  question: (id: string) => request<QuestionDetail>(`/api/questions/${encodeURIComponent(id)}`),
  quizzes: (topic: string) => request<QuizQuestion[]>('/api/quizzes', { query: { topic } }),
  search: (q: string, signal?: AbortSignal) => request<SearchResult>('/api/search', { query: { q }, signal }),

  // review
  reviewQueue: (q: { topic?: string; limit?: number; newLimit?: number }) => request<ReviewQueue>('/api/review/queue', { query: q }),
  gradePreview: (questionId: string) => request<GradePreview>(`/api/review/${encodeURIComponent(questionId)}/preview`),
  startReviewSession: (topic?: string) => request<ReviewSessionData>('/api/review/sessions', { method: 'POST', body: { topic } }),
  grade: (questionId: string, grade: Grade, durationSeconds?: number, sessionId?: string) =>
    request<GradeResult>(`/api/review/${encodeURIComponent(questionId)}`, { method: 'POST', body: { grade, durationSeconds, sessionId } }),

  // mock
  createMock: (b: CreateMockRequest) => request<MockSessionView>('/api/mock', { method: 'POST', body: b }),
  mockHistory: (limit = 10) => request<MockSessionSummary[]>('/api/mock', { query: { limit } }),
  mock: (id: string) => request<MockSessionView>(`/api/mock/${id}`),
  answerMock: (id: string, questionId: string, grade: Grade, durationSeconds?: number) =>
    request<GradeResult>(`/api/mock/${id}/answers`, { method: 'POST', body: { questionId, grade, durationSeconds } }),
  finishMock: (id: string) => request<MockResult>(`/api/mock/${id}/finish`, { method: 'POST', body: {} }),

  // personal
  dashboard: () => request<DashboardData>('/api/me/dashboard', { query: { tz: tz() } }),
  studyTime: (seconds: number) => request<void>('/api/me/study-time', { method: 'POST', body: { seconds }, headers: { 'X-Timezone': tz() } }),
  saveGoals: (dailyGoalMinutes: number, interviewDate: string | null) => request<void>('/api/me/goals', { method: 'PUT', body: { dailyGoalMinutes, interviewDate } }),
  saveArticleProgress: (slug: string, percent: number) => request<void>(`/api/articles/${encodeURIComponent(slug)}/progress`, { method: 'PUT', body: { percent } }),
  progress: () => request<ProgressSummary>('/api/me/progress', { query: { tz: tz() } }),
  bookmarks: () => request<BookmarkItem[]>('/api/me/bookmarks'),
  addBookmark: (type: 'article' | 'question', id: string) => request<void>(`/api/me/bookmarks/${type}/${encodeURIComponent(id)}`, { method: 'PUT' }),
  removeBookmark: (type: 'article' | 'question', id: string) => request<void>(`/api/me/bookmarks/${type}/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  markRead: (slug: string) => request<void>(`/api/articles/${encodeURIComponent(slug)}/read`, { method: 'POST' }),
};
