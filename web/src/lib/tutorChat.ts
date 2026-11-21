import type { TutorAnswer, TutorQuestion, TutorReference } from '../api/types';

/** Một tin nhắn trong khung chat Ôn tập với AI, dựng từ trạng thái câu hỏi do backend trả về. */
export type ChatMessage =
  | { kind: 'question'; key: string; q: TutorQuestion }
  | { kind: 'user'; key: string; text: string; mode: TutorAnswer['inputMode'] }
  | { kind: 'feedback'; key: string; a: TutorAnswer; questionDone: boolean }
  | { kind: 'hint'; key: string; n: number; text: string }
  | { kind: 'reveal'; key: string; q: TutorQuestion; reference: TutorReference }
  | { kind: 'skipped'; key: string; q: TutorQuestion; reference: TutorReference | null };

export const ANGLE_LABEL: Record<string, string> = {
  concept: 'Khái niệm', compare: 'So sánh', scenario: 'Tình huống', debug: 'Gỡ lỗi', design: 'Thiết kế', tradeoff: 'Đánh đổi',
};

export const VERDICT_LABEL: Record<TutorAnswer['verdict'], string> = {
  CORRECT: 'Đạt', PARTIAL: 'Đúng một phần', INCORRECT: 'Chưa đúng', NO_ANSWER: 'Chưa trả lời',
};

/**
 * Thứ tự: câu hỏi → (câu trả lời → nhận xét → gợi ý k nếu lần trả lời thứ k chưa đạt)* → đáp án (khi phải xem đáp án)
 * hoặc ghi chú bỏ qua. Gợi ý k luôn đi sau lần trả lời thứ k chưa đạt.
 */
export function buildChat(questions: TutorQuestion[]): ChatMessage[] {
  const out: ChatMessage[] = [];
  for (const q of questions) {
    out.push({ kind: 'question', key: `q-${q.id}`, q });
    q.answers.forEach((a, i) => {
      const k = `${q.id}-${a.attemptNo}`;
      out.push({ kind: 'user', key: `u-${k}`, text: a.inputMode === 'DONT_KNOW' ? 'Tôi không biết' : a.text, mode: a.inputMode });
      if (a.inputMode !== 'DONT_KNOW') out.push({ kind: 'feedback', key: `f-${k}`, a, questionDone: q.status === 'DONE' });
      const hint = q.hintsShown[i];
      if (!a.passed && hint) out.push({ kind: 'hint', key: `h-${k}`, n: i + 1, text: hint });
    });
    if (q.status === 'DONE' && q.outcome === 'REVEALED' && q.reference) {
      out.push({ kind: 'reveal', key: `r-${q.id}`, q, reference: q.reference });
    } else if (q.status === 'DONE' && q.outcome === 'SKIPPED') {
      out.push({ kind: 'skipped', key: `s-${q.id}`, q, reference: q.reference });
    }
  }
  return out;
}
