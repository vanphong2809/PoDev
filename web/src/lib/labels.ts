import type { Grade, LevelSlug, Mastery, TopicSlug } from '../api/types';

export const TOPICS: { slug: TopicSlug; name: string; blurb: string }[] = [
  { slug: 'java', name: 'Java Core & JVM', blurb: 'JVM, GC, concurrency, collections, Java 21' },
  { slug: 'spring', name: 'Spring', blurb: 'IoC, Boot, MVC, JPA, @Transactional, testing' },
  { slug: 'design-pattern', name: 'Design Pattern', blurb: 'GoF trong Spring, khi nào dùng, khi nào không' },
  { slug: 'solid-clean', name: 'SOLID & Clean Architecture', blurb: 'Hexagonal, DDD nhẹ, ranh giới module' },
  { slug: 'system-design', name: 'System Design', blurb: 'Scale, rate limiter, consistency, trade-off' },
  { slug: 'security', name: 'Security', blurb: 'OAuth2, JWT, OWASP, bảo mật API' },
  { slug: 'kafka', name: 'Kafka', blurb: 'Exactly-once, partition, consumer group' },
  { slug: 'redis', name: 'Redis', blurb: 'Cluster, cache pattern, lock, cấu trúc dữ liệu' },
  { slug: 'database', name: 'Database', blurb: 'Isolation, index, query plan, transaction' },
  { slug: 'elasticsearch', name: 'Elasticsearch', blurb: 'BM25, mapping, shard, tối ưu truy vấn' },
  { slug: 'aws', name: 'AWS', blurb: 'VPC, ECS/EKS, IAM, kiến trúc microservice' },
  { slug: 'devops', name: 'DevOps', blurb: 'Docker, Kubernetes, CI/CD, IaC, SRE' },
  { slug: 'ai', name: 'AI & Agents', blurb: 'LLM, RAG, tool use, MCP, multi-agent' },
];

export const LEVELS: { slug: LevelSlug; name: string }[] = [
  { slug: 'basic', name: 'Cơ bản' },
  { slug: 'intermediate', name: 'Trung cấp' },
  { slug: 'advanced', name: 'Nâng cao' },
  { slug: 'expert', name: 'Chuyên gia' },
];

export const topicName = (s: string) => TOPICS.find((t) => t.slug === s)?.name ?? s;
export const levelName = (s: string) => LEVELS.find((l) => l.slug === s)?.name ?? s;

export const GRADES: { grade: Grade; label: string; hint: string; key: string }[] = [
  { grade: 'FORGOT', label: 'Quên', hint: 'Ôn lại sau 10 phút', key: '1' },
  { grade: 'HARD', label: 'Mơ hồ', hint: 'Nhớ không rõ', key: '2' },
  { grade: 'GOOD', label: 'Nhớ', hint: 'Trả lời được', key: '3' },
  { grade: 'EASY', label: 'Thành thạo', hint: 'Dễ, giãn lịch ôn', key: '4' },
];
export const gradeName = (g: Grade) => GRADES.find((x) => x.grade === g)?.label ?? g;

export const MASTERY_LABEL: Record<Mastery, string> = { NEW: 'Mới', LEARNING: 'Đang học', MASTERED: 'Thành thạo' };

/** Khoảng ôn dự kiến: 600 → "10 phút", 7200 → "2 giờ", 86400 → "1 ngày". */
export function formatInterval(seconds: number): string {
  if (seconds < 3600) return `${Math.max(1, Math.round(seconds / 60))} phút`;
  if (seconds < 84600) return `${Math.round(seconds / 3600)} giờ`;
  return `${Math.round(seconds / 86400)} ngày`;
}

/** 160 → "2h 40p", 45 → "45p", 120 → "2h". */
export function formatMinutes(total: number): string {
  const m = Math.max(0, Math.round(total));
  const h = Math.floor(m / 60);
  const r = m % 60;
  if (h === 0) return `${r}p`;
  return r === 0 ? `${h}h` : `${h}h ${r}p`;
}

export function formatSeconds(s: number): string {
  if (s < 60) return `${Math.round(s)} giây`;
  const m = Math.floor(s / 60);
  const r = Math.round(s % 60);
  return r ? `${m} phút ${r} giây` : `${m} phút`;
}

export function formatDue(iso: string | null | undefined, now = Date.now()): string {
  if (!iso) return '—';
  const diff = new Date(iso).getTime() - now;
  if (diff <= 0) return 'Đến hạn';
  const min = diff / 60000;
  if (min < 60) return `Sau ${Math.max(1, Math.round(min))} phút`;
  const h = min / 60;
  if (h < 24) return `Sau ${Math.round(h)} giờ`;
  return `Sau ${Math.round(h / 24)} ngày`;
}
