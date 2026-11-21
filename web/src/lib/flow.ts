// Sơ đồ luồng (sequence diagram) cho khối ```flow trong bài viết: parser + layout.
// Thuần TypeScript, không phụ thuộc DOM/React để test được bằng node.
//
// Cú pháp (mỗi dòng một lệnh, dòng trống và dòng bắt đầu bằng # bị bỏ qua):
//   title: Tiêu đề sơ đồ
//   actors: Client, OrderService, Database        (tuỳ chọn; mặc định theo thứ tự xuất hiện)
//   Client -> OrderService: placeOrder()          (lời gọi, nét liền)
//   OrderService --> Client: 201 Created          (trả về, nét đứt)
//   OrderService -x Client: 500                   (lỗi, màu đỏ)
//   OrderService -> OrderService: kiểm tra        (tự gọi)
//   note OrderService: ghi chú trên một actor
//   note: ghi chú trải ngang sơ đồ
// Sau nhãn có thể thêm " | giải thích dài hơn" để hiện ở dòng chú thích bên dưới khi tới bước đó.

export type FlowLineStyle = 'solid' | 'dashed' | 'error';

export interface FlowMessage { kind: 'msg'; from: number; to: number; label: string; detail: string; style: FlowLineStyle }
export interface FlowNote { kind: 'note'; over: number | null; label: string; detail: string }
export type FlowStep = FlowMessage | FlowNote;

export interface FlowSpec { title: string; actors: string[]; steps: FlowStep[]; errors: string[] }

const ARROW = /^(.+?)\s+(-->|->|-x)\s+(.+?)\s*:\s*(.*)$/;
const NOTE = /^note(?:\s+(.+?))?\s*:\s*(.*)$/i;
const STYLE: Record<string, FlowLineStyle> = { '->': 'solid', '-->': 'dashed', '-x': 'error' };

function splitDetail(raw: string): { label: string; detail: string } {
  const i = raw.indexOf(' | ');
  return i < 0 ? { label: raw.trim(), detail: '' } : { label: raw.slice(0, i).trim(), detail: raw.slice(i + 3).trim() };
}

export function parseFlow(src: string): FlowSpec {
  const spec: FlowSpec = { title: '', actors: [], steps: [], errors: [] };
  let declared = false;
  const actor = (name: string, lineNo: number): number => {
    const n = name.trim();
    let i = spec.actors.indexOf(n);
    if (i < 0) {
      if (declared) spec.errors.push(`dòng ${lineNo}: actor "${n}" chưa khai báo trong actors`);
      i = spec.actors.push(n) - 1;
    }
    return i;
  };

  src.replace(/\r\n/g, '\n').split('\n').forEach((rawLine, idx) => {
    const line = rawLine.trim();
    const lineNo = idx + 1;
    if (!line || line.startsWith('#')) return;

    const kv = /^(title|actors)\s*:\s*(.*)$/i.exec(line);
    if (kv) {
      if (kv[1].toLowerCase() === 'title') spec.title = kv[2].trim();
      else {
        spec.actors = kv[2].split(',').map((s) => s.trim()).filter(Boolean);
        declared = true;
      }
      return;
    }
    const a = ARROW.exec(line);
    if (a) {
      const { label, detail } = splitDetail(a[4]);
      spec.steps.push({ kind: 'msg', from: actor(a[1], lineNo), to: actor(a[3], lineNo), label, detail, style: STYLE[a[2]] });
      return;
    }
    const n = NOTE.exec(line);
    if (n) {
      const { label, detail } = splitDetail(n[2]);
      spec.steps.push({ kind: 'note', over: n[1] ? actor(n[1], lineNo) : null, label, detail });
      return;
    }
    spec.errors.push(`dòng ${lineNo}: không hiểu "${line}"`);
  });

  if (spec.steps.length === 0) spec.errors.push('sơ đồ không có bước nào');
  if (spec.actors.length === 0) spec.errors.push('sơ đồ không có actor nào');
  return spec;
}

// ------------------------------------------------------------------ layout

const PAD_X = 16;
const CHAR_W = 6.7; // bề rộng trung bình một ký tự ở cỡ chữ 12.5px
const LINE_H = 16;

export interface LaidMessage {
  kind: 'msg'; self: false; style: FlowLineStyle; x1: number; x2: number; y: number;
  lines: string[]; labelX: number; labelY: number;
}
export interface LaidSelf {
  kind: 'msg'; self: true; style: FlowLineStyle; x: number; y: number; dir: 1 | -1; loopH: number;
  lines: string[]; labelX: number; labelY: number; anchor: 'start' | 'end';
}
export interface LaidNote { kind: 'note'; x: number; y: number; w: number; h: number; lines: string[] }
export type LaidStep = (LaidMessage | LaidSelf | LaidNote) & { top: number; bottom: number };

export interface FlowLayout {
  width: number; height: number; colW: number;
  headerH: number; actors: { x: number; lines: string[] }[];
  steps: LaidStep[];
}

/** Ngắt dòng theo từ; từ dài hơn maxChars được giữ nguyên trên một dòng riêng. */
export function wrapText(text: string, maxChars: number): string[] {
  const max = Math.max(6, Math.floor(maxChars));
  const out: string[] = [];
  let cur = '';
  for (const word of text.split(/\s+/).filter(Boolean)) {
    if (!cur) cur = word;
    else if (cur.length + 1 + word.length <= max) cur += ' ' + word;
    else { out.push(cur); cur = word; }
  }
  if (cur) out.push(cur);
  return out.length ? out : [''];
}

const widest = (lines: string[]) => Math.max(...lines.map((l) => l.length)) * CHAR_W;
const clamp = (v: number, lo: number, hi: number) => Math.min(Math.max(v, lo), Math.max(lo, hi));

export function layoutFlow(spec: FlowSpec): FlowLayout {
  const n = Math.max(1, spec.actors.length);
  const colW = n <= 2 ? 230 : n === 3 ? 200 : n === 4 ? 170 : 150;
  const width = PAD_X * 2 + colW * n;
  const xs = spec.actors.map((_, i) => PAD_X + colW * (i + 0.5));

  const actors = spec.actors.map((name, i) => ({ x: xs[i], lines: wrapText(name, (colW - 28) / 7.2) }));
  const headerH = Math.max(...actors.map((a) => a.lines.length), 1) * 17 + 16;

  let y = headerH + 12;
  const steps: LaidStep[] = spec.steps.map((s) => {
    const top = y;
    if (s.kind === 'note') {
      const w = s.over === null ? width - PAD_X * 2 : Math.min(colW * 1.7, width - PAD_X * 2);
      const cx = s.over === null ? width / 2 : clamp(xs[s.over], PAD_X + w / 2, width - PAD_X - w / 2);
      const lines = wrapText(s.label, (w - 20) / CHAR_W);
      const h = lines.length * LINE_H + 12;
      y += 8 + h + 8;
      return { kind: 'note', x: cx - w / 2, y: top + 8, w, h, lines, top, bottom: y };
    }
    if (s.from === s.to) {
      const x = xs[s.from];
      const dir: 1 | -1 = s.from === n - 1 && n > 1 ? -1 : 1; // cột cuối: vòng sang trái để nhãn không tràn
      const room = dir === 1 ? width - PAD_X - (x + 40) : x - 40 - PAD_X;
      const lines = wrapText(s.label, room / CHAR_W);
      const loopH = Math.max(22, lines.length * LINE_H + 2);
      y += 12 + loopH + 12;
      return {
        kind: 'msg', self: true, style: s.style, x, y: top + 12, dir, loopH, lines,
        labelX: x + dir * 40, labelY: top + 12 + (loopH - lines.length * LINE_H) / 2 + 12,
        anchor: dir === 1 ? 'start' : 'end', top, bottom: y,
      };
    }
    const x1 = xs[s.from];
    const x2 = xs[s.to];
    const span = Math.abs(x2 - x1);
    const maxW = Math.min(Math.max(span, 260) - 20, width - PAD_X * 2 - 8);
    const lines = wrapText(s.label, maxW / CHAR_W);
    const half = widest(lines) / 2;
    const labelX = clamp((x1 + x2) / 2, PAD_X + half, width - PAD_X - half);
    const arrowY = top + 10 + lines.length * LINE_H + 5;
    y = arrowY + 12;
    return { kind: 'msg', self: false, style: s.style, x1, x2, y: arrowY, lines, labelX, labelY: top + 10 + 12, top, bottom: y };
  });

  return { width, height: y + 10, colW, headerH, actors, steps };
}

/** Thời gian dừng ở một bước khi tự phát (ms), dài hơn với chú thích dài. */
export function stepDuration(step: FlowStep): number {
  const chars = step.label.length + step.detail.length;
  return Math.min(5200, 1500 + chars * 32);
}
