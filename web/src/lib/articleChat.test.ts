import { describe, expect, it } from 'vitest';
import { loadMessages, pickModel, saveMessages, toHistory, type ChatMsg } from './articleChat';

const models = [{ id: 'a', label: 'A', note: null }, { id: 'b', label: 'B', note: null }];

class MemStore {
  data = new Map<string, string>();
  getItem(k: string) { return this.data.get(k) ?? null; }
  setItem(k: string, v: string) { this.data.set(k, v); }
  removeItem(k: string) { this.data.delete(k); }
}

describe('toHistory', () => {
  it('bỏ tin lỗi, giữ tin cuối và bắt đầu bằng tin người dùng', () => {
    const msgs: ChatMsg[] = [
      { role: 'user', text: 'q1' }, { role: 'model', text: 'a1' },
      { role: 'user', text: 'q2' }, { role: 'model', text: 'lỗi', error: true },
      { role: 'user', text: 'q3' }, { role: 'model', text: 'a3' },
    ];
    expect(toHistory(msgs, 3)).toEqual([{ role: 'user', text: 'q2' }, { role: 'user', text: 'q3' }, { role: 'model', text: 'a3' }]);
    expect(toHistory(msgs, 2)).toEqual([{ role: 'user', text: 'q3' }, { role: 'model', text: 'a3' }]);
    expect(toHistory([{ role: 'model', text: 'x' }])).toEqual([]);
  });
});

describe('pickModel', () => {
  it('ưu tiên model đã nhớ, rồi mặc định, rồi model đầu', () => {
    expect(pickModel(models, 'a', 'b')).toBe('b');
    expect(pickModel(models, 'b', 'zzz')).toBe('b');
    expect(pickModel(models, null, null)).toBe('a');
    expect(pickModel([], 'a', 'a')).toBeNull();
  });
});

describe('lưu hội thoại theo bài', () => {
  it('ghi rồi đọc lại, bỏ dữ liệu hỏng, xoá khi rỗng', () => {
    const s = new MemStore();
    saveMessages('kafka', [{ role: 'user', text: 'hi' }], s);
    expect(loadMessages('kafka', s)).toEqual([{ role: 'user', text: 'hi' }]);
    expect(loadMessages('redis', s)).toEqual([]);
    s.setItem('iv.articleChat.bad', '{nope');
    expect(loadMessages('bad', s)).toEqual([]);
    saveMessages('kafka', [], s);
    expect(s.getItem('iv.articleChat.kafka')).toBeNull();
  });
});
