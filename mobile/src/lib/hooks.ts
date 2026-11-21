import { useEffect, useRef, useState } from 'react';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import type { Grade, Page } from '../api/types';
import { useAuth } from './auth';

const useScope = () => useAuth().user?.id ?? 'guest';

export const useTopics = () => { const s = useScope(); return useQuery({ queryKey: ['topics', s], queryFn: api.topics, staleTime: 5 * 60_000 }); };
export function useArticle(slug: string) { const s = useScope(); return useQuery({ queryKey: ['article', s, slug], queryFn: () => api.article(slug) }); }
export function useArticleList(topic: string) { const s = useScope(); return useQuery({ queryKey: ['articles', s, 'topic', topic], queryFn: () => api.articles({ topic, size: 6, sort: 'level' }) }); }
export function useQuestionList(topic: string) { const s = useScope(); return useQuery({ queryKey: ['questions', s, 'topic', topic], queryFn: () => api.questions({ topic, size: 6, sort: 'frequent' }) }); }
export function useQuestion(id: string) { const s = useScope(); return useQuery({ queryKey: ['question', s, id], queryFn: () => api.question(id) }); }
export function useProgress() { const { user } = useAuth(); return useQuery({ queryKey: ['progress', user?.id], queryFn: api.progress, enabled: !!user }); }
export function useBookmarks() { const { user } = useAuth(); return useQuery({ queryKey: ['bookmarks', user?.id], queryFn: api.bookmarks, enabled: !!user }); }
export function useMockHistory() { const { user } = useAuth(); return useQuery({ queryKey: ['mock-history', user?.id], queryFn: () => api.mockHistory(10), enabled: !!user }); }
export function useReviewQueue(topic?: string) {
  const { user } = useAuth();
  return useQuery({ queryKey: ['review-queue', user?.id, topic ?? 'all'], queryFn: () => api.reviewQueue({ topic, limit: 20, newLimit: 10 }), enabled: !!user, staleTime: Infinity, gcTime: 0 });
}

export function useToggleBookmark() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ type, id, on }: { type: 'article' | 'question'; id: string; on: boolean }) => (on ? api.addBookmark(type, id) : api.removeBookmark(type, id)),
    onSuccess: () => { for (const k of ['bookmarks', 'articles', 'article', 'questions', 'question']) qc.invalidateQueries({ queryKey: [k] }); },
  });
}
export function useGrade() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, grade, seconds }: { id: string; grade: Grade; seconds?: number }) => api.grade(id, grade, seconds),
    onSuccess: () => { for (const k of ['progress', 'questions', 'question']) qc.invalidateQueries({ queryKey: [k] }); },
  });
}

export function useDebounced<T>(value: T, ms = 300): T {
  const [v, setV] = useState(value);
  useEffect(() => { const t = setTimeout(() => setV(value), ms); return () => clearTimeout(t); }, [value, ms]);
  return v;
}
/** Giây đã trôi qua kể từ khi `resetKey` đổi. */
export function useStopwatch(resetKey: unknown) {
  const start = useRef(Date.now());
  useEffect(() => { start.current = Date.now(); }, [resetKey]);
  return () => Math.max(0, Math.round((Date.now() - start.current) / 1000));
}

// ---- danh sách phân trang (tải thêm) ----
export function useInfinitePage<T>(key: unknown[], fetchPage: (page: number) => Promise<Page<T>>) {
  const s = useScope();
  const q = useInfiniteQuery({
    queryKey: [...key, s],
    queryFn: ({ pageParam }) => fetchPage(pageParam as number),
    initialPageParam: 0,
    getNextPageParam: (last: Page<T>) => (last.page + 1 < last.totalPages ? last.page + 1 : undefined),
  });
  const items = q.data?.pages.flatMap((p) => p.items) ?? [];
  return { ...q, items, total: q.data?.pages[0]?.totalItems ?? 0 };
}
