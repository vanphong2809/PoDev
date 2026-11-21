import { useArticleTags, useArticles, useTopics } from '../lib/hooks';
import { useListParams } from '../lib/useListParams';
import { LEVELS, topicName } from '../lib/labels';
import { ArticleCard } from '../components/Cards';
import { FilterChip, FilterRow, FilterSubLabel } from '../components/FilterChips';
import { Async, Button, EmptyState, PageHeader, Pagination } from '../components/ui';

const READ_TIMES = [
  { value: 'short', label: '< 10 phút' }, { value: 'medium', label: '10–20 phút' }, { value: 'long', label: '> 20 phút' },
];

export default function Articles() {
  const { filters, page, update } = useListParams();
  const topics = useTopics();
  const tags = useArticleTags(filters.topic);
  const q = useArticles({ topic: filters.topic, level: filters.level, q: filters.q, readTime: filters.readTime, tag: filters.tag, page, size: 12 });
  const topicChips = (topics.data ?? []).filter((t) => t.articleCount > 0);
  const total = q.data?.totalItems;
  const clear = () => update({ topic: undefined, level: undefined, q: undefined, readTime: undefined, tag: undefined });

  return (
    <>
      <PageHeader title="Bài viết chuyên sâu"
        subtitle={`${total !== undefined ? `${total} bài viết · ` : ''}đọc để hiểu bản chất trước khi luyện câu hỏi`} />

      <div className="mb-6 flex flex-col gap-3 border-b border-neutral-border pb-5">
        <FilterRow label="CHỦ ĐỀ">
          <FilterChip active={!filters.topic} onClick={() => update({ topic: undefined, tag: undefined })}>Tất cả</FilterChip>
          {topicChips.map((t) => <FilterChip key={t.slug} active={filters.topic === t.slug} onClick={() => update({ topic: t.slug, tag: undefined })}>{topicName(t.slug)}</FilterChip>)}
        </FilterRow>
        <FilterRow label="CẤP ĐỘ">
          <FilterChip active={!filters.level} onClick={() => update({ level: undefined })}>Tất cả</FilterChip>
          {LEVELS.map((l) => <FilterChip key={l.slug} active={filters.level === l.slug} onClick={() => update({ level: l.slug })}>{l.name}</FilterChip>)}
          <FilterSubLabel>THỜI GIAN ĐỌC</FilterSubLabel>
          {READ_TIMES.map((r) => <FilterChip key={r.value} active={filters.readTime === r.value} onClick={() => update({ readTime: filters.readTime === r.value ? undefined : r.value })}>{r.label}</FilterChip>)}
        </FilterRow>
        {(tags.data?.length ?? 0) > 0 && (
          <FilterRow label="TAG">
            {tags.data!.map((t) => <FilterChip key={t.tag} small active={filters.tag === t.tag} onClick={() => update({ tag: filters.tag === t.tag ? undefined : t.tag })}>{t.tag}</FilterChip>)}
          </FilterRow>)}
        {filters.q && (
          <FilterRow label="TỪ KHOÁ">
            <FilterChip active onClick={() => update({ q: undefined })}>{filters.q} ×</FilterChip>
          </FilterRow>)}
      </div>

      <Async q={q} rows={5} empty={(d) => d.items.length === 0 ? (
        <EmptyState title="Không có bài viết phù hợp" hint="Thử bỏ bớt bộ lọc."
          action={<Button onClick={clear}>Xoá bộ lọc</Button>} />) : null}>
        {(d) => (
          <>
            <div className="grid grid-cols-[minmax(0,1fr)] gap-6 md:grid-cols-2 xl:grid-cols-3">{d.items.map((a) => <ArticleCard key={a.id} a={a} />)}</div>
            <Pagination page={d.page} totalPages={d.totalPages} onPage={(p) => update({ ...filters, page: p })} />
          </>
        )}
      </Async>
    </>
  );
}
