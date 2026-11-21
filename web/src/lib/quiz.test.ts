import { describe, expect, it } from 'vitest';
import type { QuizQuestion } from '../api/types';
import { isCorrect, matching, optionStatus, percent, pickQuestions, shuffled } from './quiz';

const mk = (id: string, level: QuizQuestion['level'], type: QuizQuestion['type']): QuizQuestion => ({
  id, topic: 'java', subtopic: 'Core', level, type, tags: ['x'], question: 'q', code: null,
  options: ['a', 'b', 'c', 'd'], answers: type === 'single' ? [0] : [0, 2], explanation: 'e', article: null,
});
const ALL = [mk('1', 'basic', 'single'), mk('2', 'basic', 'multiple'), mk('3', 'expert', 'single'), mk('4', 'expert', 'multiple')];

describe('isCorrect', () => {
  it('chọn 1: đúng khi trùng đáp án', () => {
    expect(isCorrect([1], [1])).toBe(true);
    expect(isCorrect([0], [1])).toBe(false);
  });
  it('chọn nhiều: phải đủ và không thừa, không phụ thuộc thứ tự', () => {
    expect(isCorrect([2, 0], [0, 2])).toBe(true);
    expect(isCorrect([0], [0, 2])).toBe(false);
    expect(isCorrect([0, 1, 2], [0, 2])).toBe(false);
    expect(isCorrect([], [0, 2])).toBe(false);
  });
});

describe('optionStatus', () => {
  it('trước khi nộp chỉ phân biệt đã chọn hay chưa', () => {
    expect(optionStatus(0, [0], [1], false)).toBe('selected');
    expect(optionStatus(1, [0], [1], false)).toBe('idle');
  });
  it('sau khi nộp: đúng, sai, bỏ sót', () => {
    expect(optionStatus(0, [0, 1], [0, 2], true)).toBe('correct');
    expect(optionStatus(1, [0, 1], [0, 2], true)).toBe('wrong');
    expect(optionStatus(2, [0, 1], [0, 2], true)).toBe('missed');
    expect(optionStatus(3, [0, 1], [0, 2], true)).toBe('idle');
  });
});

describe('lọc và chọn câu', () => {
  it('lọc theo level và type', () => {
    expect(matching(ALL, { level: 'basic', type: 'all' }).map((q) => q.id)).toEqual(['1', '2']);
    expect(matching(ALL, { level: 'all', type: 'multiple' }).map((q) => q.id)).toEqual(['2', '4']);
    expect(matching(ALL, { level: 'expert', type: 'single' }).map((q) => q.id)).toEqual(['3']);
  });
  it('không trộn thì giữ thứ tự, cắt theo count; count 0 = tất cả', () => {
    const f = { level: 'all' as const, type: 'all' as const, count: 2, shuffle: false };
    expect(pickQuestions(ALL, f).map((q) => q.id)).toEqual(['1', '2']);
    expect(pickQuestions(ALL, { ...f, count: 0 })).toHaveLength(4);
  });
  it('trộn giữ nguyên tập phần tử và không đổi mảng gốc', () => {
    const src = [1, 2, 3, 4, 5];
    const out = shuffled(src, () => 0.3);
    expect([...out].sort()).toEqual(src);
    expect(src).toEqual([1, 2, 3, 4, 5]);
  });
});

describe('percent', () => {
  it('làm tròn và an toàn khi chia cho 0', () => {
    expect(percent(7, 10)).toBe(70);
    expect(percent(1, 3)).toBe(33);
    expect(percent(0, 0)).toBe(0);
  });
});
