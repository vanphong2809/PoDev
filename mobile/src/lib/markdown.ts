// AUTO-COPY từ web/src/lib/markdown.ts bằng scripts/sync-shared.sh — đừng sửa ở đây.
// Tiền xử lý bài viết: tách callout (:::tip|pitfall|interview Tiêu đề ... :::) và dựng mục lục.
// Thuần TypeScript, không phụ thuộc DOM/React để test được bằng node.

export type CalloutKind = 'tip' | 'pitfall' | 'interview';

export interface MdSegment { type: 'md'; text: string; ids: string[] }
export interface CalloutSegment { type: 'callout'; kind: CalloutKind; title: string; text: string }
export type Segment = MdSegment | CalloutSegment;
export interface TocItem { level: 2 | 3; text: string; id: string }
export interface ParsedDoc { segments: Segment[]; toc: TocItem[] }

const CALLOUT_OPEN = /^:::(tip|pitfall|interview)(?:[ \t]+(.*))?$/;
const FENCE = /^\s{0,3}(`{3,}|~{3,})/;

export function slugify(text: string): string {
  const s = text
    .normalize('NFD').replace(/[̀-ͯ]/g, '')
    .replace(/đ/g, 'd').replace(/Đ/g, 'D')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
  return s || 'muc';
}

/** Bỏ ký hiệu inline đơn giản để lấy chữ thuần cho tiêu đề mục. */
export function plainHeading(raw: string): string {
  return raw
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/[`*_]/g, '')
    .replace(/\s+#+\s*$/, '')
    .trim();
}

function headingsOf(text: string): { level: 2 | 3; text: string }[] {
  const out: { level: 2 | 3; text: string }[] = [];
  let fence: string | null = null;
  for (const line of text.split('\n')) {
    const f = FENCE.exec(line);
    if (f) {
      if (fence === null) fence = f[1][0];
      else if (f[1][0] === fence) fence = null;
      continue;
    }
    if (fence) continue;
    const m = /^(#{2,3})\s+(.+?)\s*$/.exec(line);
    if (m) out.push({ level: m[1].length as 2 | 3, text: plainHeading(m[2]) });
  }
  return out;
}

export function parseDoc(md: string): ParsedDoc {
  const lines = md.replace(/\r\n/g, '\n').split('\n');
  const raw: ({ type: 'md'; text: string } | CalloutSegment)[] = [];
  let buf: string[] = [];
  let fence: string | null = null;
  let callout: { kind: CalloutKind; title: string; body: string[] } | null = null;

  const flush = () => {
    const t = buf.join('\n').trim();
    if (t) raw.push({ type: 'md', text: t });
    buf = [];
  };

  for (const line of lines) {
    const f = FENCE.exec(line);
    if (f) {
      if (fence === null) fence = f[1][0];
      else if (f[1][0] === fence) fence = null;
    }
    if (fence === null && !f) {
      if (callout) {
        if (line.trim() === ':::') {
          raw.push({ type: 'callout', kind: callout.kind, title: callout.title, text: callout.body.join('\n').trim() });
          callout = null;
          continue;
        }
      } else {
        const m = CALLOUT_OPEN.exec(line.trim());
        if (m) {
          flush();
          callout = { kind: m[1] as CalloutKind, title: (m[2] ?? '').trim(), body: [] };
          continue;
        }
      }
    }
    (callout ? callout.body : buf).push(line);
  }
  if (callout) { // callout không đóng: coi như hết bài, vẫn hiển thị
    raw.push({ type: 'callout', kind: callout.kind, title: callout.title, text: callout.body.join('\n').trim() });
  }
  flush();

  const used = new Map<string, number>();
  const toc: TocItem[] = [];
  const segments: Segment[] = raw.map((s) => {
    if (s.type === 'callout') return s;
    const ids: string[] = [];
    for (const h of headingsOf(s.text)) {
      const base = slugify(h.text);
      const n = (used.get(base) ?? 0) + 1;
      used.set(base, n);
      const id = n === 1 ? base : `${base}-${n}`;
      ids.push(id);
      toc.push({ level: h.level, text: h.text, id });
    }
    return { type: 'md', text: s.text, ids };
  });
  return { segments, toc };
}

/** Thời gian đọc ước tính cho phần hiển thị (200 từ/phút). */
export function estimateReadMinutes(md: string): number {
  const words = md.split(/\s+/).filter(Boolean).length;
  return Math.max(1, Math.round(words / 200));
}
