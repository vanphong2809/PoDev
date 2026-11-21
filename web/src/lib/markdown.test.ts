import { describe, expect, it } from 'vitest';
import { parseDoc, slugify } from './markdown';

describe('slugify', () => {
  it('bỏ dấu tiếng Việt', () => {
    expect(slugify('1. Tại sao Đồng bộ?')).toBe('1-tai-sao-dong-bo');
  });
  it('không bao giờ rỗng', () => {
    expect(slugify('???')).toBe('muc');
  });
});

describe('parseDoc', () => {
  const md = [
    '## Một', 'văn bản', '',
    ':::tip Mẹo nhỏ', 'nội dung **đậm**', ':::', '',
    '```java', '## không phải heading', ':::tip giả', '```', '',
    '## Một', '### Con',
  ].join('\n');

  it('tách callout và giữ nguyên code fence', () => {
    const d = parseDoc(md);
    const callouts = d.segments.filter((s) => s.type === 'callout');
    expect(callouts).toHaveLength(1);
    expect(callouts[0]).toMatchObject({ kind: 'tip', title: 'Mẹo nhỏ' });
    const mdText = d.segments.filter((s) => s.type === 'md').map((s) => (s as { text: string }).text).join('\n');
    expect(mdText).toContain(':::tip giả');
  });

  it('mục lục bỏ qua heading trong code và khử trùng id', () => {
    const d = parseDoc(md);
    expect(d.toc.map((t) => t.id)).toEqual(['mot', 'mot-2', 'con']);
    expect(d.toc.map((t) => t.level)).toEqual([2, 2, 3]);
  });

  it('callout không đóng vẫn hiển thị', () => {
    const d = parseDoc(':::pitfall Lỗi\nthiếu dấu đóng');
    expect(d.segments).toHaveLength(1);
    expect(d.segments[0]).toMatchObject({ type: 'callout', kind: 'pitfall' });
  });
});
