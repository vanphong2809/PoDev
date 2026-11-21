import { useMemo, useState } from 'react';
import hljs from 'highlight.js/lib/core';
import java from 'highlight.js/lib/languages/java';
import sql from 'highlight.js/lib/languages/sql';
import json from 'highlight.js/lib/languages/json';
import yaml from 'highlight.js/lib/languages/yaml';
import bash from 'highlight.js/lib/languages/bash';
import lua from 'highlight.js/lib/languages/lua';
import javascript from 'highlight.js/lib/languages/javascript';
import properties from 'highlight.js/lib/languages/properties';
import http from 'highlight.js/lib/languages/http';
import { IconCheck } from './icons';

hljs.registerLanguage('java', java);
hljs.registerLanguage('sql', sql);
hljs.registerLanguage('json', json);
hljs.registerLanguage('yaml', yaml);
hljs.registerLanguage('bash', bash);
hljs.registerLanguage('lua', lua);
hljs.registerLanguage('javascript', javascript);
hljs.registerLanguage('properties', properties);
hljs.registerLanguage('http', http);

function escapeHtml(s: string) {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

const LANG_LABEL: Record<string, string> = {
  sql: 'SQL', json: 'JSON', yaml: 'YAML', http: 'HTTP', java: 'Java', bash: 'Bash', lua: 'Lua', javascript: 'JavaScript', properties: 'Properties',
};

export function CodeBlock({ language, text, exact }: { language?: string; text: string; /** Kích thước đúng thiết kế Subframe (CodeBlock): header px-4 py-2, dòng 14/22. */ exact?: boolean }) {
  const [copied, setCopied] = useState(false);
  const lang = (language ?? '').toLowerCase();
  const html = useMemo(() => {
    const code = text.replace(/\n$/, '');
    if (lang && hljs.getLanguage(lang)) {
      try { return hljs.highlight(code, { language: lang, ignoreIllegals: true }).value; } catch { /* rơi xuống escape */ }
    }
    return escapeHtml(code); // "text"/không rõ ngôn ngữ: không auto-detect để tránh tô màu sai
  }, [text, lang]);

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(text.replace(/\n$/, ''));
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch { /* clipboard bị chặn: bỏ qua */ }
  };

  if (exact) {
    return (
      <div className="code-exact not-prose flex w-full flex-col items-start overflow-hidden rounded-lg border border-solid border-code-border bg-code-background">
        <div className="flex w-full items-center justify-between border-b border-solid border-code-border px-4 py-2">
          <span className="text-caption-bold text-code-comment">{LANG_LABEL[lang] ?? (lang ? lang[0].toUpperCase() + lang.slice(1) : 'Text')}</span>
          <button type="button" onClick={copy} aria-label="Sao chép mã" className="flex cursor-pointer items-center gap-1.5 text-code-font">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
              <rect x="8" y="8" width="14" height="14" rx="2" ry="2" /><path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2" />
            </svg>
            <span className="text-caption">{copied ? 'Đã chép' : 'Sao chép'}</span>
          </button>
        </div>
        <div className="w-full overflow-x-auto py-3">
          <pre className="m-0 w-max min-w-full px-4 font-mono text-[14px] leading-[22px]"><code className="hljs font-mono" dangerouslySetInnerHTML={{ __html: html }} /></pre>
        </div>
      </div>
    );
  }

  return (
    <div className="not-prose overflow-hidden rounded-lg border border-code-border bg-code-background">
      <div className="flex items-center justify-between border-b border-code-border px-3 py-1.5 text-caption text-code-comment">
        <span className="font-mono">{lang || 'text'}</span>
        <button onClick={copy} className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 hover:text-code-font" aria-label="Sao chép mã">
          {copied ? <><IconCheck size={14} />Đã chép</> : 'Sao chép'}
        </button>
      </div>
      <pre className="m-0 overflow-x-auto p-4 text-code-small">
        <code className="hljs font-mono" dangerouslySetInnerHTML={{ __html: html }} />
      </pre>
    </div>
  );
}
