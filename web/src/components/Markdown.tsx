import { memo, type ReactNode } from 'react';
import ReactMarkdown, { type Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { parseDoc, type CalloutKind } from '../lib/markdown';
import { CodeBlock } from './CodeBlock';
import { FlowDiagram } from './FlowDiagram';
import { IconAlert, IconLightbulb, IconMessage } from './icons';
import { cx } from './ui';

interface HastNode { type: string; tagName?: string; properties?: Record<string, unknown>; children?: HastNode[] }

/** rehype plugin thuần: gán id cho h2/h3 theo thứ tự (id do parseDoc sinh, khớp mục lục). */
function rehypeHeadingIds(ids: string[]) {
  return () => (tree: HastNode) => {
    let i = 0;
    const walk = (n: HastNode) => {
      if (n.type === 'element' && (n.tagName === 'h2' || n.tagName === 'h3') && i < ids.length) {
        n.properties = { ...(n.properties ?? {}), id: ids[i++] };
      }
      n.children?.forEach(walk);
    };
    walk(tree);
  };
}

const text = (c: ReactNode): string =>
  typeof c === 'string' ? c : Array.isArray(c) ? c.map(text).join('') : '';

const components: Components = {
  // react-markdown v9: block code = <pre><code class="language-x">; inline code không có <pre>.
  pre: ({ children }) => <>{children}</>,
  code: ({ className, children }) => {
    const m = /language-([\w+-]+)/.exec(className ?? '');
    const raw = text(children);
    if (m?.[1] === 'flow') return <FlowDiagram source={raw} />; // sơ đồ luồng có hoạt ảnh (lib/flow.ts)
    if (m || raw.includes('\n')) return <CodeBlock language={m?.[1]} text={raw} />;
    return <code className="inline">{children}</code>;
  },
  a: ({ href, children }) => {
    const external = /^https?:\/\//.test(href ?? '');
    return <a href={href} {...(external ? { target: '_blank', rel: 'noopener noreferrer' } : {})}>{children}</a>;
  },
  table: ({ children }) => <div className="table-wrap"><table>{children}</table></div>,
};

/** Callout dùng nền trung tính, chỉ có vạch trái và icon mang màu để không lấn át nội dung bài. */
const CALLOUT: Record<CalloutKind, { label: string; box: string; icon: ReactNode }> = {
  tip: { label: 'Mẹo', box: 'border-l-neutral-400', icon: <IconLightbulb size={18} className="text-subtext-color" /> },
  pitfall: { label: 'Cạm bẫy', box: 'border-l-warning-600', icon: <IconAlert size={18} className="text-warning-600" /> },
  interview: { label: 'Phỏng vấn', box: 'border-l-brand-500', icon: <IconMessage size={18} className="text-brand-600" /> },
};

function Md({ text: t, ids = [] }: { text: string; ids?: string[] }) {
  return <ReactMarkdown remarkPlugins={[remarkGfm]} rehypePlugins={[rehypeHeadingIds(ids)]} components={components}>{t}</ReactMarkdown>;
}

export const Markdown = memo(function Markdown({ source, className }: { source: string; className?: string }) {
  const doc = parseDoc(source);
  return (
    <div className={cx('prose-iv', className)}>
      {doc.segments.map((s, i) => s.type === 'md'
        ? <Md key={i} text={s.text} ids={s.ids} />
        : (
          <aside key={i} className={cx('rounded-lg border border-neutral-border border-l-4 bg-subtle-background p-4 text-[15px] leading-6', CALLOUT[s.kind].box)}>
            <div className="mb-1 flex items-center gap-2 text-body-bold text-default-font">
              {CALLOUT[s.kind].icon}<span>{s.title || CALLOUT[s.kind].label}</span>
            </div>
            <div className="prose-iv !text-[15px] !leading-6 text-default-font"><Md text={s.text} /></div>
          </aside>
        ))}
    </div>
  );
});

/** Markdown ngắn (đáp án chi tiết của câu hỏi): cùng bộ render nhưng cỡ chữ nhỏ hơn. */
export function MarkdownInline({ source }: { source: string }) {
  return <div className="prose-iv !text-[15px] !leading-[26px]"><Md text={source} /></div>;
}
