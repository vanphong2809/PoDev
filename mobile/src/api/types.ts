// AUTO-COPY từ web/src/api/types.ts bằng scripts/sync-shared.sh — đừng sửa ở đây.
// Khớp docs/API.md và các record trong backend `web/dto`. File này được sao sang mobile/src/api/types.ts
// bằng scripts/sync-shared.sh — chỉ sửa ở web.

export type TopicSlug =
  | 'java' | 'spring' | 'design-pattern' | 'solid-clean' | 'system-design' | 'security'
  | 'kafka' | 'redis' | 'database' | 'elasticsearch' | 'aws';
export type LevelSlug = 'basic' | 'intermediate' | 'advanced' | 'expert';
export type Grade = 'FORGOT' | 'HARD' | 'GOOD' | 'EASY';
export type Mastery = 'NEW' | 'LEARNING' | 'MASTERED';

export interface UserDto { id: string; email: string; displayName: string; role: string }
export interface AuthResponse {
  accessToken: string; tokenType: string; expiresIn: number; refreshToken: string | null; user: UserDto;
}

export interface TopicInfo {
  slug: TopicSlug; name: string; articleCount: number; questionCount: number;
  questionsByLevel: Partial<Record<LevelSlug, number>>;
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
  shortAnswer: string; detail: string; code: CodeBlock | null; followups: string[]; pitfalls: string[];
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
export interface BookmarkItem {
  type: 'article' | 'question'; id: string; title: string; topic: TopicSlug; level: LevelSlug; slug: string | null; createdAt: string;
}
export interface ProblemDetail { status: number; detail?: string; title?: string; fields?: Record<string, string> }
