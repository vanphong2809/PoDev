import { memo } from 'react';
import { Linking, Platform, ScrollView, Text, View, type LayoutChangeEvent } from 'react-native';
import { parseDoc, type CalloutKind } from '../lib/markdown';
import { parseBlocks, type Block, type Inline } from '../lib/mdBlocks';
import { useTheme } from '../lib/theme';
import { T } from './ui';

const MONO = Platform.select({ ios: 'Menlo', android: 'monospace', default: 'monospace' });

function Spans({ nodes, base }: { nodes: Inline[]; base: { color: string; codeBg: string; link: string } }) {
  return (
    <>
      {nodes.map((n, i) => {
        switch (n.t) {
          case 'text': return <Text key={i}>{n.v}</Text>;
          case 'code': return <Text key={i} style={{ fontFamily: MONO, fontSize: 13.5, backgroundColor: base.codeBg }}>{` ${n.v} `}</Text>;
          case 'bold': return <Text key={i} style={{ fontWeight: '700' }}><Spans nodes={n.c} base={base} /></Text>;
          case 'italic': return <Text key={i} style={{ fontStyle: 'italic' }}><Spans nodes={n.c} base={base} /></Text>;
          case 'link': return <Text key={i} accessibilityRole="link" style={{ color: base.link, textDecorationLine: 'underline' }}
            onPress={() => { if (/^https?:\/\//.test(n.href)) Linking.openURL(n.href).catch(() => {}); }}><Spans nodes={n.c} base={base} /></Text>;
          default: return null;
        }
      })}
    </>
  );
}

export function CodeView({ text, lang }: { text: string; lang?: string }) {
  const { c } = useTheme();
  return (
    <View style={{ borderRadius: 8, borderWidth: 1, borderColor: c.codeBorder, backgroundColor: c.codeBg, overflow: 'hidden' }}>
      <View style={{ paddingHorizontal: 12, paddingVertical: 6, borderBottomWidth: 1, borderBottomColor: c.codeBorder }}>
        <Text style={{ color: c.codeMuted, fontSize: 12, fontFamily: MONO }}>{lang || 'text'}</Text>
      </View>
      <ScrollView horizontal showsHorizontalScrollIndicator contentContainerStyle={{ padding: 12 }}>
        <Text selectable style={{ color: c.codeText, fontFamily: MONO, fontSize: 12.5, lineHeight: 19 }}>{text.replace(/\n$/, '')}</Text>
      </ScrollView>
    </View>
  );
}

const CALLOUT_LABEL: Record<CalloutKind, string> = { tip: 'Mẹo', pitfall: 'Cạm bẫy', interview: 'Phỏng vấn' };

function BlockView({ b, size, onHeading, headingId }: { b: Block; size: number; onHeading?: (id: string, y: number) => void; headingId?: string }) {
  const { c } = useTheme();
  const line = Math.round(size * 1.62);
  const base = { color: c.text, codeBg: c.subtle, link: c.brandText };
  switch (b.t) {
    case 'heading': {
      const onLayout = (e: LayoutChangeEvent) => { if (headingId) onHeading?.(headingId, e.nativeEvent.layout.y); };
      return <View onLayout={onLayout} style={{ marginTop: b.level === 2 ? 14 : 6 }} accessibilityRole="header">
        <Text style={{ color: c.text, fontWeight: '600', fontSize: b.level === 2 ? 22 : 18, lineHeight: b.level === 2 ? 30 : 26, letterSpacing: -0.3 }}><Spans nodes={b.c} base={base} /></Text></View>;
    }
    case 'p': return <Text style={{ color: c.text, fontSize: size, lineHeight: line }}><Spans nodes={b.c} base={base} /></Text>;
    case 'quote': return <View style={{ borderLeftWidth: 3, borderLeftColor: c.brand, paddingLeft: 12 }}><Text style={{ color: c.subtext, fontSize: size, lineHeight: line, fontStyle: 'italic' }}><Spans nodes={b.c} base={base} /></Text></View>;
    case 'list': return (
      <View style={{ gap: 6 }}>{b.items.map((it, i) => (
        <View key={i} style={{ flexDirection: 'row', gap: 8 }}>
          <Text style={{ color: c.subtext, fontSize: size, lineHeight: line, width: b.ordered ? 22 : 12 }}>{b.ordered ? `${i + 1}.` : '•'}</Text>
          <Text style={{ flex: 1, color: c.text, fontSize: size, lineHeight: line }}><Spans nodes={it} base={base} /></Text>
        </View>))}</View>);
    case 'code': return <CodeView text={b.text} lang={b.lang} />;
    case 'table': {
      const cols = b.head.length;
      const w = cols <= 2 ? 170 : 150;
      const cell = (nodes: Inline[], head: boolean, key: number) => (
        <View key={key} style={{ width: w, padding: 8, borderRightWidth: 1, borderRightColor: c.border }}>
          <Text style={{ color: c.text, fontSize: 13.5, lineHeight: 19, fontWeight: head ? '700' : '400' }}><Spans nodes={nodes} base={base} /></Text></View>);
      return (
        <ScrollView horizontal style={{ borderWidth: 1, borderColor: c.border, borderRadius: 8 }}>
          <View>
            <View style={{ flexDirection: 'row', backgroundColor: c.subtle, borderBottomWidth: 1, borderBottomColor: c.border }}>{b.head.map((h, i) => cell(h, true, i))}</View>
            {b.rows.map((r, ri) => <View key={ri} style={{ flexDirection: 'row', borderBottomWidth: ri === b.rows.length - 1 ? 0 : 1, borderBottomColor: c.border }}>
              {Array.from({ length: cols }, (_, i) => cell(r[i] ?? [], false, i))}</View>)}
          </View>
        </ScrollView>);
    }
  }
}

/** Bài viết: callout + khối Markdown. `onHeading(id, y)` báo vị trí y (so với khối này) để cuộn tới mục. */
export const Markdown = memo(function Markdown({ source, size = 17, onHeading }: { source: string; size?: number; onHeading?: (id: string, y: number) => void }) {
  const { c } = useTheme();
  const doc = parseDoc(source);
  const tone = (k: CalloutKind) => ({ tip: [c.infoBg, c.info], pitfall: [c.warningBg, c.warning], interview: [c.brandSoft, c.brandText] }[k]);

  return (
    <View style={{ gap: 14 }}>
      {doc.segments.map((s, si) => {
        if (s.type === 'callout') {
          const [bg, fg] = tone(s.kind);
          return (
            <View key={si} style={{ backgroundColor: bg, borderRadius: 10, padding: 14, gap: 6 }}>
              <T v="bold" style={{ color: fg }}>{s.title || CALLOUT_LABEL[s.kind]}</T>
              {parseBlocks(s.text).map((b, bi) => <BlockView key={bi} b={b} size={size - 2} />)}
            </View>);
        }
        let h = 0;
        return parseBlocks(s.text).map((b, bi) => (
          <BlockView key={`${si}-${bi}`} b={b} size={size} onHeading={onHeading} headingId={b.t === 'heading' ? s.ids[h++] : undefined} />));
      })}
    </View>
  );
});

export function MarkdownInline({ source }: { source: string }) { return <Markdown source={source} size={15} />; }
