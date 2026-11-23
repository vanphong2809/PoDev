import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import type { Grade, LevelSlug, TopicSlug } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { TOPICS } from './labels';
import { P } from './permissions';

/** Key chứa userId: cache `state` cá nhân không rò giữa tài khoản. */
const useScope = () => useAuth().user?.id ?? 'guest';

export const useTopics = () => { const s = useScope(); return useQuery({ queryKey: ['topics', s], queryFn: api.topics, staleTime: 5 * 60_000 }); };

export const useTopicHub = (slug: string) => { const s = useScope(); return useQuery({ queryKey: ['topic-hub', s, slug], queryFn: () => api.topicHub(slug) }); };

export interface TopicOption { slug: TopicSlug; name: string; blurb: string }
/**
 * Danh sách chủ đề cho bộ lọc, lưới chủ đề, onboarding...: lấy từ API để chủ đề mới (thêm ở backend)
 * tự xuất hiện; tên hiển thị và mô tả lấy từ labels nếu có, thứ tự theo labels, chủ đề lạ xếp cuối.
 * Khi API chưa trả về thì dùng danh sách tĩnh trong labels.
 */
export function useTopicOptions(): TopicOption[] {
  const { data } = useTopics();
  if (!data?.length) return TOPICS;
  const order = new Map(TOPICS.map((t, i) => [t.slug, i] as const));
  return data
    .map((t) => TOPICS.find((x) => x.slug === t.slug) ?? { slug: t.slug, name: t.name, blurb: '' })
    .sort((a, b) => (order.get(a.slug) ?? 999) - (order.get(b.slug) ?? 999));
}

export function useArticles(p: { topic?: string; level?: string; q?: string; readTime?: string; tag?: string; sort?: string; page?: number; size?: number }) {
  const s = useScope();
  return useQuery({ queryKey: ['articles', s, p], queryFn: () => api.articles(p), placeholderData: (prev) => prev });
}
export const useArticleTags = (topic?: string) => useQuery({ queryKey: ['article-tags', topic ?? 'all'], queryFn: () => api.articleTags(topic), staleTime: 5 * 60_000 });
export const useArticle = (slug: string) => { const s = useScope(); return useQuery({ queryKey: ['article', s, slug], queryFn: () => api.article(slug) }); };

export function useQuestions(p: { topic?: string; level?: string; frequent?: boolean; q?: string; article?: string; status?: string; sort?: string; page?: number; size?: number }, enabled = true) {
  const s = useScope();
  return useQuery({ queryKey: ['questions', s, p], queryFn: () => api.questions(p), placeholderData: (prev) => prev, enabled });
}
export function useExams() { const { user, can } = useAuth(); return useQuery({ queryKey: ['exams', user?.id], queryFn: api.exams, enabled: !!user && can(P.EXAMS_VIEW) }); }
export function useExamHistory() { const { user, can } = useAuth(); return useQuery({ queryKey: ['exam-history', user?.id], queryFn: api.examHistory, enabled: !!user && can(P.EXAMS_VIEW) }); }
export const useQuestionPosition = (id: string) => useQuery({ queryKey: ['question-position', id], queryFn: () => api.questionPosition(id), staleTime: 5 * 60_000 });
export const useGradePreview = (id: string) => useQuery({ queryKey: ['grade-preview', id], queryFn: () => api.gradePreview(id), enabled: !!id });
export const useQuestion = (id: string) => { const s = useScope(); return useQuery({ queryKey: ['question', s, id], queryFn: () => api.question(id) }); };

export const useQuizzes = (topic: string) => useQuery({ queryKey: ['quizzes', topic], queryFn: () => api.quizzes(topic), staleTime: 5 * 60_000 });

export function useProgress() {
  const { user, can } = useAuth();
  return useQuery({ queryKey: ['progress', user?.id], queryFn: api.progress, enabled: !!user && can(P.PROGRESS_VIEW) });
}
export function useDashboard() {
  const { user, can } = useAuth();
  return useQuery({ queryKey: ['dashboard', user?.id], queryFn: api.dashboard, enabled: !!user && can(P.DASHBOARD_VIEW) });
}
export function useBookmarks() {
  const { user, can } = useAuth();
  return useQuery({ queryKey: ['bookmarks', user?.id], queryFn: api.bookmarks, enabled: !!user && can(P.SAVED_VIEW) });
}
export function useMockHistory() {
  const { user, can } = useAuth();
  return useQuery({ queryKey: ['mock-history', user?.id], queryFn: () => api.mockHistory(10), enabled: !!user && can(P.MOCK_RUN) });
}

/** Bắt đầu/tiếp tục phiên ôn tập; cố định trong suốt phiên, làm mới khi vào lại trang. */
export function useReviewSession(topic?: string) {
  const { user, can } = useAuth();
  return useQuery({
    queryKey: ['review-session', user?.id, topic ?? 'all'],
    queryFn: () => api.startReviewSession(topic),
    enabled: !!user && can(P.REVIEW_RUN), staleTime: Infinity, gcTime: 0,
  });
}

export function useReviewQueue(topic?: string, enabled = true) {
  const { user, can } = useAuth();
  return useQuery({
    queryKey: ['review-queue', user?.id, topic ?? 'all'],
    queryFn: () => api.reviewQueue({ topic, limit: 20, newLimit: 10 }),
    enabled: !!user && can(P.REVIEW_RUN) && enabled,
    staleTime: Infinity, // hàng đợi cố định trong một phiên ôn; làm mới khi vào lại
    gcTime: 0,
  });
}

export function useToggleBookmark() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ type, id, on }: { type: 'article' | 'question'; id: string; on: boolean }) =>
      on ? api.addBookmark(type, id) : api.removeBookmark(type, id),
    onSuccess: () => {
      for (const k of ['bookmarks', 'articles', 'article', 'questions', 'question']) qc.invalidateQueries({ queryKey: [k] });
    },
  });
}

export function useGrade() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, grade, seconds, sessionId }: { id: string; grade: Grade; seconds?: number; sessionId?: string }) => api.grade(id, grade, seconds, sessionId),
    onSuccess: () => {
      for (const k of ['progress', 'questions', 'question', 'dashboard', 'grade-preview']) qc.invalidateQueries({ queryKey: [k] });
    },
  });
}

export function useDebounced<T>(value: T, ms = 300): T {
  const [v, setV] = useState(value);
  useEffect(() => { const t = setTimeout(() => setV(value), ms); return () => clearTimeout(t); }, [value, ms]);
  return v;
}

/** Đếm giây đã trôi qua kể từ `resetKey` thay đổi (dùng cho durationSeconds). */
export function useStopwatch(resetKey: unknown) {
  const [start, setStart] = useState(() => Date.now());
  useEffect(() => { setStart(Date.now()); }, [resetKey]);
  return () => Math.max(0, Math.round((Date.now() - start) / 1000));
}

// Sở thích onboarding (lưu cục bộ, không gửi server ở v0.1)
export interface Prefs { onboarded: boolean; level: LevelSlug; topics: TopicSlug[] }
const PREFS_KEY = 'iv-prefs';
const DEFAULT_PREFS: Prefs = { onboarded: false, level: 'intermediate', topics: [] };
export function loadPrefs(): Prefs {
  try { return { ...DEFAULT_PREFS, ...JSON.parse(localStorage.getItem(PREFS_KEY) ?? '{}') }; } catch { return DEFAULT_PREFS; }
}
export function savePrefs(p: Prefs) { try { localStorage.setItem(PREFS_KEY, JSON.stringify(p)); } catch { /* ignore */ } }
export function usePrefs(): [Prefs, (p: Partial<Prefs>) => void] {
  const [prefs, setPrefs] = useState<Prefs>(loadPrefs);
  return [prefs, (patch) => setPrefs((cur) => { const n = { ...cur, ...patch }; savePrefs(n); return n; })];
}

export function useTutorSessions() { const { user, can } = useAuth(); return useQuery({ queryKey: ['tutor-sessions', user?.id], queryFn: api.tutorSessions, enabled: !!user && can(P.TUTOR_CHAT) }); }
export function useTutorQuota() { const { user, can } = useAuth(); return useQuery({ queryKey: ['tutor-quota', user?.id], queryFn: api.tutorQuota, enabled: !!user && can(P.TUTOR_CHAT) }); }
