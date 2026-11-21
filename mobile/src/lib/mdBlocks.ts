// Parser Markdown → khối + inline cho React Native (thuần TS, test được bằng node).
// Hỗ trợ đúng tập con mà nội dung dùng: heading ##/###, đoạn, danh sách (-,*,1.), code fence, bảng GFM, blockquote.

export type Inline =
  | { t: 'text'; v: string }
  | { t: 'code'; v: string }
  | { t: 'bold'; c: Inline[] }
  | { t: 'italic'; c: Inline[] }
  | { t: 'link'; href: string; c: Inline[] };

export type Block =
  | { t: 'heading'; level: 2 | 3; c: Inline[]; plain: string }
  | { t: 'p'; c: Inline[] }
  | { t: 'list'; ordered: boolean; items: Inline[][] }
  | { t: 'code'; lang: string; text: string }
  | { t: 'table'; head: Inline[][]; rows: Inline[][][] }
  | { t: 'quote'; c: Inline[] };

const TOKEN = /(`[^`\n]+`)|(\*\*(?:[^*]|\*(?!\*))+\*\*)|(\*[^*\s](?:[^*\n]*[^*\s])?\*)|(\[[^\]\n]+\]\([^)\s]+\))/;

export function parseInline(src: string): Inline[] {
  const out: Inline[] = [];
  let rest = src;
  while (rest.length) {
    const m = TOKEN.exec(rest);
    if (!m) { out.push({ t: 'text', v: rest }); break; }
    if (m.index > 0) out.push({ t: 'text', v: rest.slice(0, m.index) });
    const tok = m[0];
    if (m[1]) out.push({ t: 'code', v: tok.slice(1, -1) });
    else if (m[2]) out.push({ t: 'bold', c: parseInline(tok.slice(2, -2)) });
    else if (m[3]) out.push({ t: 'italic', c: parseInline(tok.slice(1, -1)) });
    else {
      const lm = /^\[([^\]]+)\]\(([^)]+)\)$/.exec(tok)!;
      out.push({ t: 'link', href: lm[2], c: parseInline(lm[1]) });
    }
    rest = rest.slice(m.index + tok.length);
  }
  return out;
}

export function plainText(src: string): string {
  return src.replace(/\[([^\]]+)\]\([^)]*\)/g, '$1').replace(/[`*_]/g, '').replace(/\s+#+\s*$/, '').trim();
}

const splitRow = (line: string): string[] => {
  let s = line.trim();
  if (s.startsWith('|')) s = s.slice(1);
  if (s.endsWith('|')) s = s.slice(0, -1);
  return s.split(/(?<!\\)\|/).map((x) => x.trim().replace(/\\\|/g, '|'));
};
const isSep = (line: string) => /^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$/.test(line);

export function parseBlocks(md: string): Block[] {
  const lines = md.replace(/\r\n/g, '\n').split('\n');
  const out: Block[] = [];
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    if (!line.trim()) { i++; continue; }

    const fence = /^\s{0,3}(`{3,}|~{3,})\s*([\w+-]*)/.exec(line);
    if (fence) {
      const mark = fence[1][0];
      const body: string[] = [];
      i++;
      while (i < lines.length && !new RegExp(`^\\s{0,3}\\${mark}{3,}\\s*$`).test(lines[i])) body.push(lines[i++]);
      i++; // dòng đóng (hoặc hết bài)
      out.push({ t: 'code', lang: fence[2] ?? '', text: body.join('\n') });
      continue;
    }

    const h = /^(#{2,3})\s+(.+?)\s*$/.exec(line);
    if (h) { out.push({ t: 'heading', level: h[1].length as 2 | 3, c: parseInline(h[2]), plain: plainText(h[2]) }); i++; continue; }

    if (line.trimStart().startsWith('|') && i + 1 < lines.length && isSep(lines[i + 1])) {
      const head = splitRow(line).map(parseInline);
      i += 2;
      const rows: Inline[][][] = [];
      while (i < lines.length && lines[i].trimStart().startsWith('|')) rows.push(splitRow(lines[i++]).map(parseInline));
      out.push({ t: 'table', head, rows });
      continue;
    }

    const li = /^\s*([-*+]|\d+\.)\s+(.*)$/.exec(line);
    if (li) {
      const ordered = /\d/.test(li[1]);
      const items: Inline[][] = [];
      while (i < lines.length) {
        const m = /^\s*([-*+]|\d+\.)\s+(.*)$/.exec(lines[i]);
        if (m && /\d/.test(m[1]) === ordered) {
          let text = m[2];
          i++;
          // dòng nối tiếp (thụt lề, không phải mục mới)
          while (i < lines.length && lines[i].trim() && /^\s{2,}\S/.test(lines[i]) && !/^\s*([-*+]|\d+\.)\s+/.test(lines[i])) text += ' ' + lines[i++].trim();
          items.push(parseInline(text));
        } else if (!lines[i].trim() && i + 1 < lines.length && /^\s*([-*+]|\d+\.)\s+/.test(lines[i + 1]) && /\d/.test(/^\s*([-*+]|\d+\.)/.exec(lines[i + 1])![1]) === ordered) {
          i++; // dòng trống giữa các mục cùng danh sách
        } else break;
      }
      out.push({ t: 'list', ordered, items });
      continue;
    }

    if (line.startsWith('>')) {
      const q: string[] = [];
      while (i < lines.length && lines[i].startsWith('>')) q.push(lines[i++].replace(/^>\s?/, ''));
      out.push({ t: 'quote', c: parseInline(q.join(' ')) });
      continue;
    }

    const para: string[] = [];
    while (i < lines.length && lines[i].trim() && !/^\s{0,3}(`{3,}|~{3,})/.test(lines[i]) && !/^#{2,3}\s/.test(lines[i])
      && !/^\s*([-*+]|\d+\.)\s+/.test(lines[i]) && !lines[i].startsWith('>') && !lines[i].trimStart().startsWith('|')) para.push(lines[i++].trim());
    if (para.length) out.push({ t: 'p', c: parseInline(para.join(' ')) });
    else { out.push({ t: 'p', c: parseInline(line.trim()) }); i++; } // an toàn: luôn tiến lên
  }
  return out;
}
