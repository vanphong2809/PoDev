// Khớp docs/API.md và các record trong backend `web/dto`. File này được sao sang mobile/src/api/types.ts
// bằng scripts/sync-shared.sh — chỉ sửa ở web.

export type TopicSlug =
  | 'java' | 'spring' | 'design-pattern' | 'solid-clean' | 'system-design' | 'security'
  | 'kafka' | 'redis' | 'database' | 'elasticsearch' | 'aws' | 'devops' | 'ai';
export type LevelSlug = 'basic' | 'intermediate' | 'advanced' | 'expert';
export type Grade = 'FORGOT' | 'HARD' | 'GOOD' | 'EASY';
export type Mastery = 'NEW' | 'LEARNING' | 'MASTERED';

export interface UserDto { id: string; email: string; displayName: string; role: string }
export interface AuthResponse {
  accessToken: string; tokenType: string; expiresIn: number; refreshToken: string | null; user: UserDto;
}

export interface TopicInfo {
  slug: TopicSlug; name: string; articleCount: number; questionCount: number;
  questionsByLevel: Partial<Record<LevelSlug, number>>; quizCount: number;
}
export interface ArticleRef { id: string; slug: string; title: string }
export interface ArticleState { read: boolean; bookmarked: boolean }
export interface QuestionState { mastery: Mastery; dueAt: string | null; bookmarked: boolean }

export interface ArticleSummary {
  id: string; slug: string; title: string; summary: string; topic: TopicSlug; subtopic: string;
  level: LevelSlug; readTimeMin: number; tags: string[]; updatedAt: string; state: ArticleState | null;
}
export interface QuestionSummary {
  id: string; title: string; topic: TopicSlug; subtopic: string; level: LevelSlug; frequent: boolean;
  tags: string[]; estimatedSeconds: number; article: ArticleRef | null; state: QuestionState | null;
}
export interface ArticleDetail extends ArticleSummary {
  bodyMd: string; keyTakeaways: string[]; relatedQuestions: QuestionSummary[]; relatedArticles: ArticleSummary[];
}
export interface CodeBlock { language: string; text: string }
export interface QuestionDetail extends QuestionSummary {
  /** null khi vai trò không có quyền questions.answer (backend bỏ đáp án). */
  shortAnswer: string | null; detail: string | null; code: CodeBlock | null; followups: string[]; pitfalls: string[];
}
/** Câu trắc nghiệm 4 phương án; `answers` là chỉ số (0–3) các phương án đúng, client tự chấm. */
export type QuizType = 'single' | 'multiple';
export interface QuizQuestion {
  id: string; topic: TopicSlug; subtopic: string; level: LevelSlug; type: QuizType; tags: string[];
  question: string; code: CodeBlock | null; options: string[]; answers: number[]; explanation: string; article: ArticleRef | null;
}
export interface SearchResult { articles: ArticleSummary[]; questions: QuestionSummary[] }

export interface Page<T> { items: T[]; page: number; size: number; totalItems: number; totalPages: number }

export interface ReviewCard { kind: 'DUE' | 'NEW'; dueAt: string | null; question: QuestionDetail }
export interface ReviewQueue { dueCount: number; newCount: number; cards: ReviewCard[] }
export interface GradeResult { questionId: string; nextDueAt: string; intervalDays: number; mastery: Mastery }

export interface CreateMockRequest { topic?: TopicSlug | null; level?: LevelSlug | null; frequentOnly?: boolean; count?: number }
export interface MockItem { seq: number; question: QuestionDetail; grade: Grade | null; durationSeconds: number | null }
export interface MockSessionView {
  id: string; status: string; topic: string | null; level: string | null; frequentOnly: boolean;
  totalQuestions: number; answered: number; startedAt: string; finishedAt: string | null; items: MockItem[];
}
export interface MockSessionSummary {
  id: string; status: string; topic: string | null; level: string | null; totalQuestions: number;
  answered: number; scorePercent: number | null; startedAt: string; finishedAt: string | null;
}
export interface TopicScore { topic: TopicSlug; name: string; answered: number; scorePercent: number }
export interface WeakQuestion { id: string; title: string; topic: TopicSlug; grade: Grade }
export interface MockResult {
  id: string; totalQuestions: number; answered: number; scorePercent: number; averageSeconds: number;
  byTopic: TopicScore[]; weakQuestions: WeakQuestion[]; finishedAt: string;
}

export interface TopicProgress { topic: TopicSlug; name: string; totalQuestions: number; learning: number; mastered: number; due: number }
export interface DayActivity { date: string; reviews: number }
export interface ProgressSummary {
  totalQuestions: number; learning: number; mastered: number; due: number; newCount: number;
  streakDays: number; longestStreakDays: number; reviewsToday: number; articlesRead: number; articlesTotal: number;
  last14Days: DayActivity[]; byTopic: TopicProgress[];
}
/** Phiên ôn tập: id null và total 0 nếu không có thẻ nào cần ôn. `cards` là các thẻ còn lại. */
export interface ReviewSessionData {
  id: string | null; total: number; answered: number; forgot: number; hard: number; good: number; easy: number; cards: ReviewCard[];
}
export interface GradePreview { forgotSeconds: number; hardSeconds: number; goodSeconds: number; easySeconds: number }
export interface QuestionPosition { position: number; total: number; nextId: string | null }
export interface ExamSummary { id: string; title: string; description: string; questionCount: number; attempts: number; bestCorrect: number | null; passedBefore: boolean; inProgressAttemptId: string | null }
export interface ExamQuestionView { id: string; seq: number; topic: TopicSlug; level: LevelSlug; type: 'single' | 'multiple'; question: string; options: string[] }
export type ExamAnswers = Record<string, number[]>;
export interface ExamAttemptView { attemptId: string; examId: string; title: string; startedAt: string; total: number; passMark: number; mustKnowCount: number; questions: ExamQuestionView[]; answers: ExamAnswers }
export interface ExamReviewItem { id: string; seq: number; topic: TopicSlug; level: LevelSlug; type: 'single' | 'multiple'; question: string; options: string[]; selected: number[]; correctAnswers: number[]; correct: boolean; mustKnow: boolean; explanation: string }
export interface ExamResultData { attemptId: string; examId: string; title: string; correct: number; total: number; passMark: number; passed: boolean; failedMustKnow: boolean; mustKnowTotal: number; mustKnowWrong: number; durationSeconds: number; submittedAt: string; review: ExamReviewItem[] }
export interface AttemptHistoryItem { id: string; examId: string; title: string; submittedAt: string; correct: number; total: number; passed: boolean; failedMustKnow: boolean; durationSeconds: number }
export interface TagCount { tag: string; count: number }
export type ReadTimeRange = 'short' | 'medium' | 'long';
export interface TopicHubUser { articlesRead: number; progressPercent: number; mastered: number; dueToday: number }
/** `user` và `frequentQuestions` chỉ có dữ liệu khi đã đăng nhập. */
export interface TopicHubData {
  slug: TopicSlug; name: string; articleCount: number; totalReadMinutes: number; questionCount: number; quizCount: number;
  user: TopicHubUser | null; nextArticle: ArticleSummary | null; frequentQuestions: QuestionSummary[];
}
export interface ContinueReading { article: ArticleSummary; percent: number }
export interface TopicReadProgress { topic: TopicSlug; name: string; articlesRead: number; articlesTotal: number }
/** recallPercent null = chưa ôn câu nào ở cấp độ này. */
export interface RecallCell { level: LevelSlug; recallPercent: number | null; reviewed: number }
export interface WeaknessRow { topic: TopicSlug; name: string; levels: RecallCell[] }
export interface DashboardData {
  streakDays: number; longestStreakDays: number;
  dailyGoalMinutes: number; todaySeconds: number;
  interviewDate: string | null; interviewDaysLeft: number | null;
  dueCount: number; newCount: number; queueSize: number; queueMinutes: number; queue: QuestionSummary[];
  continueReading: ContinueReading | null;
  topics: TopicReadProgress[]; weakness: WeaknessRow[];
}
export interface BookmarkItem {
  type: 'article' | 'question'; id: string; title: string; topic: TopicSlug; level: LevelSlug; slug: string | null; createdAt: string;
}
export interface ProblemDetail { status: number; detail?: string; title?: string; fields?: Record<string, string> }

// ---------------- Ôn tập với AI ----------------
export type TutorVerdict = 'CORRECT' | 'PARTIAL' | 'INCORRECT' | 'NO_ANSWER';
export type TutorOutcome = 'PASSED' | 'PASSED_WITH_HINT' | 'REVEALED' | 'SKIPPED';
export interface TutorQuota { used: number; limit: number; remaining: number }
export interface TutorReference { keyPoints: string[]; bonusPoints: string[]; pitfalls: string[]; modelAnswer: string }
export interface TutorAnswer {
  attemptNo: number; text: string; inputMode: 'TEXT' | 'VOICE' | 'DONT_KNOW'; verdict: TutorVerdict; score: number;
  covered: string[]; missing: string[]; misconceptions: string[]; feedback: string; passed: boolean; createdAt: string;
}
export interface TutorQuestion {
  id: string; seq: number; topic: string; topicName: string; level: LevelSlug; angle: string; question: string;
  status: 'ASKED' | 'HINT1' | 'HINT2' | 'DONE'; outcome: TutorOutcome | null; hintsShown: string[]; answers: TutorAnswer[];
  reference: TutorReference | null; bestScore: number | null; usedFallback: boolean; askedAt: string | null; finishedAt: string | null;
}
export interface TutorTopicStat { topic: string; topicName: string; asked: number; passed: number }
export interface TutorSessionView {
  id: string; status: 'ACTIVE' | 'ENDED'; startedAt: string; endedAt: string | null; questionCount: number; passedCount: number;
  passedFirstTry: number; passedWithHint: number; revealed: number; skipped: number; currentQuestionId: string | null;
  waitingNextQuestion: boolean; preparingNext: boolean; nextError: string | null; questions: TutorQuestion[]; topics: TutorTopicStat[]; quota: TutorQuota;
}
export interface TutorSessionSummary { id: string; status: 'ACTIVE' | 'ENDED'; startedAt: string; endedAt: string | null; questionCount: number; passedCount: number }

// ---------------- Quản trị ----------------
export interface AdminUserRow {
  id: string; email: string; displayName: string; role: string; roleName: string; locked: boolean; lockedReason: string | null;
  lockedAt: string | null; createdAt: string; lastLoginAt: string | null; aiUsedToday: number | null; canManage: boolean; canChangeRole: boolean;
}
export interface AdminStats {
  usersByRole: Record<string, number>; lockedUsers: number; newUsers7d: number; activeToday: number; active7d: number;
  aiCallsToday: number; aiCalls7d: number; aiTokensToday: number; tutorSessionsToday: number; examsSubmitted7d: number; openReports: number;
}
export interface AdminContentStatus {
  articles: number; questions: number; quizQuestions: number; exams: number; examQuestions: number;
  lastImportAt: string | null; lastImportTrigger: string | null; lastImportOk: boolean | null; lastImportSummary: string | null; lastImportError: string | null;
}
export interface AdminReportRow {
  id: string; status: 'OPEN' | 'RESOLVED' | 'DISMISSED'; reason: string; createdAt: string; reporterEmail: string | null; questionId: string;
  topic: string | null; level: string | null; question: string | null; keyPoints: string[]; modelAnswer: string | null; resolutionNote: string | null; resolvedAt: string | null;
}
export interface AdminAiSettings { enabled: boolean; dailyLimit: number; providers: string[]; primaryModel: string; editable: boolean }
export interface AdminAuditRow { id: string; actorEmail: string; actorRole: string; action: string; targetEmail: string | null; detail: string | null; createdAt: string }

// ---------------- Phân quyền (docs/PERMISSION_MATRIX_PLAN.md) ----------------
export interface PermissionInfo { code: string; label: string; sensitive: boolean; guestAllowed: boolean }
/** Nhóm chức năng = mục menu. */
export interface PermissionGroupInfo { code: string; label: string; menuPath: string; permissions: PermissionInfo[] }
export interface MyPermissions { role: string; roleName: string; signedIn: boolean; permissions: string[]; groups: PermissionGroupInfo[] }
export interface RoleInfo {
  code: string; name: string; description: string | null; system: boolean; editable: boolean;
  version: number; userCount: number; permissions: string[];
}
export interface PermissionMatrix { groups: PermissionGroupInfo[]; roles: RoleInfo[] }

// ---------------------------------------------------------------- Hoạt động người dùng (docs/USER_ACTIVITY_PLAN.md)
export interface QuizAttemptRequest { topic: string; level: string | null; total: number; correct: number; durationSeconds: number | null }
export interface AdminUserDetail { user: AdminUserRow; dailyGoalMinutes: number; interviewDate: string | null; canViewActivity: boolean }
export interface DayStudy { date: string; studySeconds: number; reviews: number }
export interface LastResult { title: string; result: string; at: string }
export interface AdminUserOverview {
  dashboard: DashboardData; progress: ProgressSummary; last14Days: DayStudy[]; lastExam: LastResult | null; lastMock: LastResult | null;
}
export type ActivityType = 'REVIEW' | 'ARTICLE' | 'EXAM' | 'MOCK' | 'TUTOR' | 'QUIZ' | 'LOGIN';
export interface ActivityItem { type: ActivityType; at: string; title: string; result: string }

// ---------------------------------------------------------------- Hỏi đáp AI theo bài viết (docs/ARTICLE_CHAT.md)
export interface ArticleChatModel { id: string; label: string; note: string | null }
export interface ArticleChatOptions { models: ArticleChatModel[]; defaultModel: string | null; webSearchAvailable: boolean; quota: TutorQuota }
export interface ArticleChatHistoryItem { role: 'user' | 'model'; text: string }
export interface ArticleChatAskRequest { question: string; model: string | null; history: ArticleChatHistoryItem[]; webSearch: boolean }
export interface ArticleChatSource { title: string; url: string }
export interface ArticleChatReply {
  answer: string; model: string; requestedModel: string; usedFallback: boolean; webSearch: boolean;
  sources: ArticleChatSource[]; quota: TutorQuota;
}
