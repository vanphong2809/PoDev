import { useCallback } from 'react';
import { useSearchParams } from 'react-router-dom';
import type { Filters } from '../components/FilterBar';

/** Bộ lọc + trang sống trong URL → chia sẻ/refresh/nút Back đều đúng. */
export function useListParams() {
  const [sp, setSp] = useSearchParams();
  const filters: Filters = {
    topic: sp.get('topic') ?? undefined, level: sp.get('level') ?? undefined, q: sp.get('q') ?? undefined,
    sort: sp.get('sort') ?? undefined, readTime: sp.get('readTime') ?? undefined, status: sp.get('status') ?? undefined, tag: sp.get('tag') ?? undefined, frequent: sp.get('frequent') === '1' || undefined,
  };
  const page = Math.max(0, Number(sp.get('page') ?? 0) || 0);

  const update = useCallback((patch: Filters & { page?: number }) => {
    setSp((cur) => {
      const n = new URLSearchParams(cur);
      const set = (k: string, v: string | undefined) => (v ? n.set(k, v) : n.delete(k));
      if ('topic' in patch) set('topic', patch.topic);
      if ('level' in patch) set('level', patch.level);
      if ('q' in patch) set('q', patch.q);
      if ('sort' in patch) set('sort', patch.sort);
      if ('readTime' in patch) set('readTime', patch.readTime);
      if ('tag' in patch) set('tag', patch.tag);
      if ('status' in patch) set('status', patch.status);
      if ('frequent' in patch) set('frequent', patch.frequent ? '1' : undefined);
      if ('page' in patch) set('page', patch.page ? String(patch.page) : undefined);
      else n.delete('page'); // đổi bộ lọc → về trang đầu
      return n;
    }, { replace: true });
  }, [setSp]);

  return { filters, page, update };
}
