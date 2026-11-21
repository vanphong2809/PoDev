import { useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import { layoutFlow, parseFlow, stepDuration, type FlowLineStyle, type LaidStep } from '../lib/flow';
import { CodeBlock } from './CodeBlock';
import { IconChevronLeft, IconChevronRight, IconPause, IconPlay, IconRefresh } from './icons';
import { cx } from './ui';

type Phase = 'shown' | 'active' | 'hidden';

/** Màu theo trạng thái bước: bước đang chạy dùng màu brand, lỗi luôn đỏ. */
function tone(style: FlowLineStyle, phase: Phase) {
  if (style === 'error') return { stroke: 'stroke-error-600', fill: 'fill-error-600', text: 'fill-error-600' };
  if (phase === 'active') return { stroke: 'stroke-brand-600', fill: 'fill-brand-600', text: 'fill-brand-700' };
  return { stroke: 'stroke-neutral-500', fill: 'fill-neutral-500', text: 'fill-default-font' };
}

function Label({ lines, x, y, anchor = 'middle', className }: { lines: string[]; x: number; y: number; anchor?: 'start' | 'middle' | 'end'; className?: string }) {
  return (
    <text x={x} y={y} textAnchor={anchor} className={cx('flow-halo text-[12.5px]', className)}>
      {lines.map((l, i) => <tspan key={i} x={x} dy={i === 0 ? 0 : 16}>{l}</tspan>)}
    </text>
  );
}

function Step({ s, phase }: { s: LaidStep; phase: Phase }) {
  const animate = phase === 'active';
  if (s.kind === 'note') {
    return (
      <g className={animate ? 'flow-anim-fade' : undefined}>
        <rect x={s.x} y={s.y} width={s.w} height={s.h} rx={6}
          className={cx('fill-warning-50', animate ? 'stroke-warning-600' : 'stroke-neutral-border')} strokeWidth={animate ? 1.5 : 1} />
        <text x={s.x + s.w / 2} y={s.y + 18} textAnchor="middle" className="fill-default-font text-[12.5px]">
          {s.lines.map((l, i) => <tspan key={i} x={s.x + s.w / 2} dy={i === 0 ? 0 : 16}>{l}</tspan>)}
        </text>
      </g>
    );
  }
  const t = tone(s.style, phase);
  const dash = s.style === 'dashed' ? '5 4' : undefined;
  const width = animate ? 2 : 1.5;

  if (s.self) {
    const { x, y, dir, loopH } = s;
    const d = `M ${x} ${y} H ${x + dir * 30} V ${y + loopH} H ${x + dir * 8}`;
    return (
      <g className={animate ? 'flow-anim-fade' : undefined}>
        <path d={d} fill="none" className={t.stroke} strokeWidth={width} strokeDasharray={dash} strokeLinejoin="round" />
        <polygon className={t.fill} points={`${x + dir * 1},${y + loopH} ${x + dir * 9},${y + loopH - 4.5} ${x + dir * 9},${y + loopH + 4.5}`} />
        <Label lines={s.lines} x={s.labelX} y={s.labelY} anchor={s.anchor} className={t.text} />
      </g>
    );
  }

  const dir = s.x2 > s.x1 ? 1 : -1;
  const tip = s.x2 - dir * 1;
  return (
    <g>
      <Label lines={s.lines} x={s.labelX} y={s.labelY} className={cx(t.text, animate && 'flow-anim-fade')} />
      <line x1={s.x1} y1={s.y} x2={tip - dir * 7} y2={s.y} className={cx(t.stroke, animate && 'flow-anim-draw')}
        strokeWidth={width} strokeDasharray={dash} style={{ transformOrigin: `${s.x1}px ${s.y}px` }} />
      <polygon className={cx(t.fill, animate && 'flow-anim-head')}
        points={`${tip},${s.y} ${tip - dir * 9},${s.y - 4.5} ${tip - dir * 9},${s.y + 4.5}`} />
      {animate && (
        <circle cx={s.x1} cy={s.y} r={4.5} className={cx(t.fill, 'flow-anim-dot')}
          style={{ '--flow-dx': `${tip - dir * 8 - s.x1}px` } as CSSProperties} />
      )}
    </g>
  );
}

const btn = 'inline-flex h-8 items-center justify-center gap-1.5 rounded-md border border-neutral-border bg-default-background px-2.5 text-caption-bold text-default-font transition-colors hover:bg-neutral-100 disabled:opacity-40 disabled:hover:bg-default-background';

/**
 * Sơ đồ luồng có hoạt ảnh cho khối ```flow. Mặc định hiện đủ sơ đồ (đọc được như hình tĩnh);
 * khi cuộn tới thì tự phát một lần, sau đó người đọc tự điều khiển từng bước.
 */
export function FlowDiagram({ source }: { source: string }) {
  const spec = useMemo(() => parseFlow(source), [source]);
  const layout = useMemo(() => layoutFlow(spec), [spec]);
  const total = spec.steps.length;

  // pos = -1: chưa phát, hiện toàn bộ sơ đồ. pos = i: đang ở bước i, các bước sau ẩn.
  const [pos, setPos] = useState(-1);
  const [playing, setPlaying] = useState(false);
  const [run, setRun] = useState(0); // đổi key để chạy lại animation khi phát lại cùng một bước
  const boxRef = useRef<HTMLDivElement>(null);
  const autoPlayed = useRef(false);

  useEffect(() => {
    if (!playing || pos < 0) return;
    const id = setTimeout(() => {
      if (pos >= total - 1) setPlaying(false);
      else setPos(pos + 1);
    }, stepDuration(spec.steps[pos]));
    return () => clearTimeout(id);
  }, [playing, pos, total, spec]);

  // Tự phát một lần khi sơ đồ vào giữa màn hình, trừ khi người dùng tắt chuyển động.
  useEffect(() => {
    const el = boxRef.current;
    if (!el || total === 0 || typeof IntersectionObserver === 'undefined') return;
    if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return;
    const io = new IntersectionObserver((entries) => {
      if (entries.some((e) => e.isIntersecting) && !autoPlayed.current) {
        autoPlayed.current = true;
        setPos((p) => (p === -1 ? 0 : p));
        setPlaying(true);
        io.disconnect();
      }
    }, { threshold: 0.55 });
    io.observe(el);
    return () => io.disconnect();
  }, [total]);

  if (spec.errors.length > 0) return <CodeBlock language="flow" text={source} />;

  const manual = () => { autoPlayed.current = true; };
  const go = (next: number) => { manual(); setPlaying(false); setPos(Math.min(total - 1, Math.max(0, next))); setRun((r) => r + 1); };
  const toggle = () => {
    manual();
    if (playing) { setPlaying(false); return; }
    if (pos < 0 || pos >= total - 1) { setPos(0); setRun((r) => r + 1); }
    setPlaying(true);
  };
  const showAll = () => { manual(); setPlaying(false); setPos(-1); };

  const current = pos >= 0 ? spec.steps[pos] : null;
  const phaseOf = (i: number): Phase => (pos < 0 || i < pos ? 'shown' : i === pos ? 'active' : 'hidden');
  const finished = pos >= total - 1 && !playing;

  return (
    <figure ref={boxRef} className="not-prose overflow-hidden rounded-lg border border-neutral-border bg-subtle-background">
      {spec.title && (
        <figcaption className="border-b border-neutral-border px-4 py-2 text-body-bold text-default-font">{spec.title}</figcaption>
      )}
      <div className="overflow-x-auto px-2 py-3">
        <svg className="flow-svg mx-auto block" width={layout.width} height={layout.height}
          viewBox={`0 0 ${layout.width} ${layout.height}`} role="img" aria-label={spec.title || 'Sơ đồ luồng'}>
          {layout.actors.map((a, i) => (
            <g key={i}>
              <line x1={a.x} y1={layout.headerH} x2={a.x} y2={layout.height - 6} className="stroke-neutral-300" strokeWidth={1} strokeDasharray="3 4" />
              <rect x={a.x - layout.colW / 2 + 8} y={1} width={layout.colW - 16} height={layout.headerH - 2} rx={6}
                className="fill-surface-card stroke-neutral-border" strokeWidth={1} />
              <text x={a.x} y={(layout.headerH - a.lines.length * 17) / 2 + 13} textAnchor="middle" className="fill-default-font text-[12.5px] font-semibold">
                {a.lines.map((l, k) => <tspan key={k} x={a.x} dy={k === 0 ? 0 : 17}>{l}</tspan>)}
              </text>
            </g>
          ))}
          {layout.steps.map((s, i) => {
            const phase = phaseOf(i);
            return (
              <g key={phase === 'active' ? `${i}-${run}` : i} style={{ opacity: phase === 'hidden' ? 0 : 1 }} aria-hidden>
                <Step s={s} phase={phase} />
              </g>
            );
          })}
        </svg>
      </div>

      <div className="flex flex-wrap items-start gap-x-3 gap-y-2 border-t border-neutral-border bg-default-background px-3 py-2">
        <div className="flex shrink-0 items-center gap-1.5">
          <button type="button" className={btn} onClick={toggle} aria-label={playing ? 'Tạm dừng' : 'Phát từng bước'}>
            {playing ? <IconPause size={14} /> : finished ? <IconRefresh size={14} /> : <IconPlay size={14} />}
            {playing ? 'Dừng' : finished ? 'Phát lại' : 'Phát'}
          </button>
          <button type="button" className={btn} onClick={() => go(pos - 1)} disabled={pos <= 0} aria-label="Bước trước"><IconChevronLeft size={14} /></button>
          <button type="button" className={btn} onClick={() => go(pos + 1)} disabled={pos >= total - 1} aria-label="Bước sau"><IconChevronRight size={14} /></button>
          {pos >= 0 && <button type="button" className={btn} onClick={showAll}>Hiện tất cả</button>}
        </div>
        <p className="m-0 min-h-[44px] min-w-0 flex-1 basis-64 text-body text-default-font">
          {current ? (
            <>
              <span className="mr-2 font-mono text-caption text-tertiary-font">{pos + 1}/{total}</span>
              <span className="font-semibold">{current.label}</span>
              {current.detail && <span className="text-subtext-color"> — {current.detail}</span>}
            </>
          ) : (
            <span className="text-subtext-color">{total} bước. Bấm Phát để xem lần lượt, hoặc dùng mũi tên để tự chuyển bước.</span>
          )}
        </p>
      </div>

      {/* Bản chữ cho trình đọc màn hình: toàn bộ các bước theo thứ tự. */}
      <ol className="sr-only">
        {spec.steps.map((s, i) => (
          <li key={i}>
            {s.kind === 'msg' ? `${spec.actors[s.from]} tới ${spec.actors[s.to]}: ` : 'Ghi chú: '}{s.label}{s.detail ? `. ${s.detail}` : ''}
          </li>
        ))}
      </ol>
    </figure>
  );
}
