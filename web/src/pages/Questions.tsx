import { useProgress, useQuestions, useTopics } from '../lib/hooks';
import { useListParams } from '../lib/useListParams';
import { LEVELS, topicName } from '../lib/labels';
import { QuestionBarRow } from '../components/Cards';
import { FilterChip, FilterRow, FilterSubLabel } from '../components/FilterChips';
import { Async, Button, EmptyState, LinkButton, PageHeader, Pagination } from '../components/ui';

const STATUSES = [
  { value: 'NEW', label: 'Mới' }, { value: 'LEARNING', label: 'Đang học' }, { value: 'MASTERED', label: 'Thành thạo' },
];

export default function Questions() {
  const { filters, page, update } = useListParams();
  const topics = useTopics();
  const progress = useProgress();
  const q = useQuestions({ topic: filters.topic, level: filters.level, q: filters.q, frequent: filters.frequent, status: filters.status, page, size: 20 });
  const topicChips = (topics.data ?? []).filter((t) => t.questionCount > 0);
  const total = q.data?.totalItems;
  const p = progress.data;
  const clear = () => update({ topic: undefined, level: undefined, q: undefined, frequent: undefined, status: undefined });
  const subtitle = [
    total !== undefined ? `${total} câu hỏi` : null,
    p ? `${p.mastered} thành thạo` : null,
    p ? `${p.due} cần ôn hôm nay` : null,
  ].filter(Boolean).join(' · ');

  return (
    <div className="flex w-full flex-col items-start gap-5">
      <PageHeader className="" title="Bộ câu hỏi phỏng vấn" subtitle={subtitle || 'Tự trả lời trước, xem đáp án sau, rồi tự chấm để hệ thống lên lịch ôn.'}
        actions={<div className="flex items-center gap-3">
          <LinkButton to="/review">Flashcard</LinkButton>
          <LinkButton to="/mock" variant="primary">Mock interview</LinkButton>
        </div>} />

      <div className="flex w-full flex-col items-start gap-3 rounded-lg border border-solid border-neutral-border bg-subtle-background p-4">
        <FilterRow label="CHỦ ĐỀ">
          <FilterChip active={!filters.topic} onClick={() => update({ topic: undefined })}>Tất cả</FilterChip>
          {topicChips.map((t) => <FilterChip key={t.slug} active={filters.topic === t.slug} onClick={() => update({ topic: t.slug })}>{topicName(t.slug)}</FilterChip>)}
        </FilterRow>
        <FilterRow label="CẤP ĐỘ">
          {LEVELS.map((l) => <FilterChip key={l.slug} active={filters.level === l.slug} onClick={() => update({ level: filters.level === l.slug ? undefined : l.slug })}>{l.name}</FilterChip>)}
          <FilterSubLabel>TRẠNG THÁI</FilterSubLabel>
          {STATUSES.map((s) => <FilterChip key={s.value} active={filters.status === s.value} onClick={() => update({ status: filters.status === s.value ? undefined : s.value })}>{s.label}</FilterChip>)}
          <FilterChip active={!!filters.frequent} onClick={() => update({ frequent: !filters.frequent || undefined })}>Hay gặp</FilterChip>
        </FilterRow>
        {filters.q && (
          <FilterRow label="TỪ KHOÁ"><FilterChip active onClick={() => update({ q: undefined })}>{filters.q} ×</FilterChip></FilterRow>)}
      </div>

      <Async q={q} rows={6} empty={(d) => d.items.length === 0 ? (
        <EmptyState title="Không có câu hỏi phù hợp" hint="Thử bỏ bớt bộ lọc."
          action={<Button onClick={clear}>Xoá bộ lọc</Button>} />) : null}>
        {(d) => (
          <>
            <div className="flex w-full flex-col items-start gap-2">{d.items.map((x) => <QuestionBarRow key={x.id} q={x} showStatus />)}</div>
            <Pagination page={d.page} totalPages={d.totalPages} onPage={(pg) => update({ ...filters, page: pg })} />
          </>
        )}
      </Async>
    </div>
  );
}
