import { describe, expect, it } from 'vitest';
import type { TutorAnswer, TutorQuestion } from '../api/types';
import { buildChat } from './tutorChat';

const ref = { keyPoints: ['a', 'b'], bonusPoints: [], pitfalls: [], modelAnswer: 'M' };
const ans = (n: number, passed: boolean, mode: TutorAnswer['inputMode'] = 'TEXT'): TutorAnswer => ({
  attemptNo: n, text: `tl${n}`, inputMode: mode, verdict: passed ? 'CORRECT' : 'INCORRECT', score: passed ? 90 : 10,
  covered: [], missing: [], misconceptions: [], feedback: 'fb', passed, createdAt: '2026-11-21T00:00:00Z',
});
const q = (over: Partial<TutorQuestion>): TutorQuestion => ({
  id: 'q1', seq: 1, topic: 'java', topicName: 'Java', level: 'basic', angle: 'concept', question: 'Q?', status: 'ASKED',
  outcome: null, hintsShown: [], answers: [], reference: null, bestScore: null, usedFallback: false, askedAt: null, finishedAt: null, ...over,
});

describe('buildChat', () => {
  it('đặt gợi ý k ngay sau lần trả lời thứ k chưa đạt, rồi hiện đáp án', () => {
    const msgs = buildChat([q({ status: 'DONE', outcome: 'REVEALED', hintsShown: ['h1', 'h2'], reference: ref,
      answers: [ans(1, false), ans(2, false), ans(3, false)] })]);
    expect(msgs.map((m) => m.kind)).toEqual(['question', 'user', 'feedback', 'hint', 'user', 'feedback', 'hint', 'user', 'feedback', 'reveal']);
  });

  it('ý còn thiếu chỉ được hiện khi câu đã kết thúc', () => {
    const open = buildChat([q({ status: 'HINT1', hintsShown: ['h1'], answers: [ans(1, false)] })]);
    expect(open.find((m) => m.kind === 'feedback')).toMatchObject({ questionDone: false });
    const done = buildChat([q({ status: 'DONE', outcome: 'REVEALED', hintsShown: ['h1', 'h2'], reference: ref,
      answers: [ans(1, false), ans(2, false), ans(3, false)] })]);
    expect(done.filter((m) => m.kind === 'feedback').every((m) => m.kind === 'feedback' && m.questionDone)).toBe(true);
  });

  it('đạt sau gợi ý 1 thì không hiện đáp án', () => {
    const msgs = buildChat([q({ status: 'DONE', outcome: 'PASSED_WITH_HINT', hintsShown: ['h1'], reference: ref,
      answers: [ans(1, false), ans(2, true)] })]);
    expect(msgs.map((m) => m.kind)).toEqual(['question', 'user', 'feedback', 'hint', 'user', 'feedback']);
  });

  it('"Tôi không biết" không có nhận xét, chỉ có gợi ý', () => {
    const msgs = buildChat([q({ status: 'HINT1', hintsShown: ['h1'], answers: [ans(1, false, 'DONT_KNOW')] })]);
    expect(msgs.map((m) => m.kind)).toEqual(['question', 'user', 'hint']);
    expect(msgs[1]).toMatchObject({ kind: 'user', text: 'Tôi không biết' });
  });

  it('câu bỏ qua có ghi chú bỏ qua', () => {
    const msgs = buildChat([q({ status: 'DONE', outcome: 'SKIPPED', reference: ref })]);
    expect(msgs.map((m) => m.kind)).toEqual(['question', 'skipped']);
  });
});
