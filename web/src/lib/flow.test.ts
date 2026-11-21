import { describe, expect, it } from 'vitest';
import { layoutFlow, parseFlow, stepDuration, wrapText } from './flow';

const SRC = [
  'title: Đặt hàng',
  'actors: Client, OrderService, Database',
  '# ghi chú của tác giả',
  'Client -> OrderService: placeOrder() | Client gửi đơn: tổng 400.000',
  'OrderService -> OrderService: kiểm tra giỏ hàng',
  'OrderService -> Database: INSERT orders',
  'Database --> OrderService: ok',
  'note OrderService: cùng transaction',
  'note: commit',
  'OrderService -x Client: 500',
].join('\n');

describe('parseFlow', () => {
  it('đọc title, actors, các loại mũi tên và note', () => {
    const f = parseFlow(SRC);
    expect(f.errors).toEqual([]);
    expect(f.title).toBe('Đặt hàng');
    expect(f.actors).toEqual(['Client', 'OrderService', 'Database']);
    expect(f.steps).toHaveLength(7);
    expect(f.steps[0]).toMatchObject({ kind: 'msg', from: 0, to: 1, label: 'placeOrder()', detail: 'Client gửi đơn: tổng 400.000', style: 'solid' });
    expect(f.steps[1]).toMatchObject({ kind: 'msg', from: 1, to: 1 });
    expect(f.steps[3]).toMatchObject({ style: 'dashed', from: 2, to: 1 });
    expect(f.steps[4]).toMatchObject({ kind: 'note', over: 1, label: 'cùng transaction' });
    expect(f.steps[5]).toMatchObject({ kind: 'note', over: null });
    expect(f.steps[6]).toMatchObject({ style: 'error' });
  });

  it('tự suy ra actors theo thứ tự xuất hiện khi không khai báo', () => {
    const f = parseFlow('Thread A -> Table: getInstance()\nThread B -> Table: getInstance()');
    expect(f.errors).toEqual([]);
    expect(f.actors).toEqual(['Thread A', 'Table', 'Thread B']);
  });

  it('báo lỗi dòng sai cú pháp, actor chưa khai báo và sơ đồ rỗng', () => {
    expect(parseFlow('actors: A, B\nA -> C: x').errors[0]).toContain('"C"');
    expect(parseFlow('A => B: x').errors.length).toBeGreaterThan(0);
    expect(parseFlow('title: rỗng').errors).toContain('sơ đồ không có bước nào');
  });

  it('nhãn có dấu hai chấm và mũi tên trong nhãn không làm hỏng parser', () => {
    const f = parseFlow('A -> B: status: NEW -> PAID');
    expect(f.errors).toEqual([]);
    expect(f.steps[0]).toMatchObject({ from: 0, to: 1, label: 'status: NEW -> PAID' });
  });
});

describe('layoutFlow', () => {
  it('các bước xếp từ trên xuống, không chồng nhau, nằm trong khung', () => {
    const f = parseFlow(SRC);
    const l = layoutFlow(f);
    expect(l.steps).toHaveLength(f.steps.length);
    let prev = l.headerH;
    for (const s of l.steps) {
      expect(s.top).toBeGreaterThanOrEqual(prev);
      expect(s.bottom).toBeGreaterThan(s.top);
      prev = s.bottom;
    }
    expect(l.height).toBeGreaterThan(prev);
    expect(l.actors.map((a) => a.x)).toEqual([...l.actors.map((a) => a.x)].sort((a, b) => a - b));
    expect(l.actors[l.actors.length - 1].x).toBeLessThan(l.width);
  });

  it('tự gọi ở cột cuối vòng sang trái', () => {
    const l = layoutFlow(parseFlow('actors: A, B\nB -> B: tự gọi'));
    const s = l.steps[0];
    expect(s.kind === 'msg' && s.self && s.dir).toBe(-1);
  });
});

describe('wrapText và stepDuration', () => {
  it('ngắt dòng theo từ, giữ từ dài nguyên vẹn', () => {
    expect(wrapText('một hai ba bốn năm', 8)).toEqual(['một hai', 'ba bốn', 'năm']);
    expect(wrapText('publishEvent(OrderPlaced)', 10)).toEqual(['publishEvent(OrderPlaced)']);
  });
  it('bước có chú thích dài dừng lâu hơn, có trần', () => {
    const f = parseFlow('A -> B: x\nA -> B: ' + 'rất dài '.repeat(100));
    expect(stepDuration(f.steps[1])).toBeGreaterThan(stepDuration(f.steps[0]));
    expect(stepDuration(f.steps[1])).toBeLessThanOrEqual(5200);
  });
});

// Chạy parser thật trên mọi khối ```flow trong content/ (bỏ qua nếu không có thư mục content, ví dụ khi build Docker).
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

describe('khối flow trong content/articles', () => {
  const dir = join(__dirname, '../../../content/articles');
  const blocks: { file: string; src: string }[] = [];
  if (existsSync(dir)) {
    for (const file of readdirSync(dir).filter((f) => f.endsWith('.md'))) {
      const md = readFileSync(join(dir, file), 'utf8');
      for (const m of md.matchAll(/^```flow\n([\s\S]*?)\n```/gm)) blocks.push({ file, src: m[1] });
    }
  }
  it.skipIf(blocks.length === 0)('mọi khối đều parse được và layout hợp lệ', () => {
    for (const b of blocks) {
      const spec = parseFlow(b.src);
      expect(spec.errors, b.file).toEqual([]);
      const l = layoutFlow(spec);
      expect(l.width, b.file).toBeLessThanOrEqual(16 * 2 + 150 * 5);
      expect(spec.title, b.file).not.toBe('');
    }
  });
});
