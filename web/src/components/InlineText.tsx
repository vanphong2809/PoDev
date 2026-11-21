import { Fragment, type ReactNode } from 'react';

/**
 * Markdown inline tối giản cho tiêu đề, câu hỏi nối tiếp, cạm bẫy, key takeaways:
 * chỉ xử lý `code` và **đậm**, không tạo thẻ khối (<p>) nên đặt được trong h1/li/span.
 */
export function InlineText({ text }: { text: string }) {
  const parts = text.split(/(`[^`\n]+`)/g);
  return (
    <>
      {parts.map((p, i) =>
        p.length > 2 && p.startsWith('`') && p.endsWith('`')
          ? <code key={i} className="inline-code">{p.slice(1, -1)}</code>
          : <Fragment key={i}>{bold(p)}</Fragment>)}
    </>
  );
}

function bold(s: string): ReactNode[] {
  return s.split(/(\*\*[^*]+\*\*)/g).map((p, i) =>
    p.length > 4 && p.startsWith('**') && p.endsWith('**')
      ? <strong key={i} className="font-semibold">{p.slice(2, -2)}</strong>
      : p);
}

/** Bỏ ký hiệu Markdown inline, dùng cho title của tab, aria-label. */
export const plainText = (s: string) => s.replace(/\*\*|`/g, '');
