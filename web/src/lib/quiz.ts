import type { LevelSlug, QuizQuestion, QuizType } from '../api/types';

/** Chấm một câu: đúng khi tập đã chọn trùng đúng tập đáp án (không chấm điểm từng phần). */
export function isCorrect(selected: number[], answers: number[]): boolean {
  return selected.length === answers.length && answers.every((a) => selected.includes(a));
}

export type OptionStatus = 'idle' | 'selected' | 'correct' | 'wrong' | 'missed';

/** Trạng thái hiển thị của một phương án. Sau khi nộp: correct (chọn đúng), wrong (chọn sai), missed (đúng nhưng bỏ sót). */
export function optionStatus(i: number, selected: number[], answers: number[], checked: boolean): OptionStatus {
  const picked = selected.includes(i);
  if (!checked) return picked ? 'selected' : 'idle';
  const right = answers.includes(i);
  if (right) return picked ? 'correct' : 'missed';
  return picked ? 'wrong' : 'idle';
}

export interface QuizFilter { level: LevelSlug | 'all'; type: QuizType | 'all'; count: number; shuffle: boolean }
export const DEFAULT_FILTER: QuizFilter = { level: 'all', type: 'all', count: 10, shuffle: true };

export function matching(all: QuizQuestion[], f: Pick<QuizFilter, 'level' | 'type'>): QuizQuestion[] {
  return all.filter((q) => (f.level === 'all' || q.level === f.level) && (f.type === 'all' || q.type === f.type));
}

/** Fisher–Yates; `rnd` tiêm vào để kiểm thử được. */
export function shuffled<T>(items: readonly T[], rnd: () => number = Math.random): T[] {
  const a = [...items];
  for (let i = a.length - 1; i > 0; i--) {
    const j = Math.floor(rnd() * (i + 1));
    [a[i], a[j]] = [a[j], a[i]];
  }
  return a;
}

/** Lọc rồi (tuỳ chọn) trộn, cắt còn `count` câu (count ≤ 0 = tất cả). */
export function pickQuestions(all: QuizQuestion[], f: QuizFilter, rnd: () => number = Math.random): QuizQuestion[] {
  const list = matching(all, f);
  const ordered = f.shuffle ? shuffled(list, rnd) : list;
  return f.count > 0 ? ordered.slice(0, f.count) : ordered;
}

export const percent = (correct: number, total: number) => (total > 0 ? Math.round((correct * 100) / total) : 0);

// ---- Điểm cao nhất theo chủ đề (lưu cục bộ, không gửi server) ----
export interface BestScore { percent: number; correct: number; total: number; at: string }
const bestKey = (topic: string) => `iv-quiz-best-${topic}`;

export function loadBest(topic: string): BestScore | null {
  try {
    const v = JSON.parse(localStorage.getItem(bestKey(topic)) ?? 'null') as BestScore | null;
    return v && typeof v.percent === 'number' ? v : null;
  } catch { return null; }
}

/** Chỉ ghi đè khi bài làm có từ 10 câu trở lên và điểm cao hơn (bài ngắn không thay được kỷ lục). */
export function saveBest(topic: string, s: { correct: number; total: number }, now = new Date()): BestScore | null {
  if (s.total < 10) return loadBest(topic);
  const cur = loadBest(topic);
  const next: BestScore = { percent: percent(s.correct, s.total), correct: s.correct, total: s.total, at: now.toISOString() };
  if (cur && cur.percent >= next.percent) return cur;
  try { localStorage.setItem(bestKey(topic), JSON.stringify(next)); } catch { /* bộ nhớ đầy hoặc bị chặn: bỏ qua */ }
  return next;
}
