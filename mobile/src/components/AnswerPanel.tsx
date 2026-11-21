import { useEffect, useState } from 'react';
import { View } from 'react-native';
import type { Grade, QuestionDetail } from '../api/types';
import { GRADES } from '../lib/labels';
import { useTheme } from '../lib/theme';
import { CodeView, MarkdownInline } from './Markdown';
import { Button, Card, T, space } from './ui';
import { Pressable } from 'react-native';

/** Thứ tự lộ đáp án: 1 ngắn → 2 chi tiết → 3 code → 4 câu hỏi nối tiếp → 5 cạm bẫy. Bước trống được bỏ qua. */
export function stagesOf(q: QuestionDetail): number[] {
  const s = [1];
  if (q.detail?.trim()) s.push(2);
  if (q.code) s.push(3);
  if (q.followups.length) s.push(4);
  if (q.pitfalls.length) s.push(5);
  return s;
}
const NEXT_LABEL: Record<number, string> = { 2: 'Xem giải thích chi tiết', 3: 'Xem ví dụ code', 4: 'Câu hỏi nối tiếp', 5: 'Cạm bẫy thường gặp' };

export function AnswerPanel({ q, onGrade, grading, gradedLabel, onOpenArticle }: {
  q: QuestionDetail; onGrade?: (g: Grade) => void; grading?: boolean; gradedLabel?: string | null; onOpenArticle?: (slug: string) => void;
}) {
  const { c } = useTheme();
  const stages = stagesOf(q);
  const [idx, setIdx] = useState(-1);
  useEffect(() => { setIdx(-1); }, [q.id]);
  const stage = idx < 0 ? 0 : stages[idx];
  const last = idx >= stages.length - 1;
  const advance = () => setIdx((i) => Math.min(stages.length - 1, i + 1));

  if (idx < 0) {
    return (
      <Card style={{ alignItems: 'center', gap: space.md, paddingVertical: space.xl }}>
        <T tone="subtext" style={{ textAlign: 'center' }}>Hãy tự trả lời thành tiếng hoặc viết ra nháp trước, rồi mới xem đáp án.</T>
        <Button title="Hiện đáp án" variant="primary" onPress={advance} style={{ alignSelf: 'stretch' }} />
      </Card>
    );
  }

  return (
    <View style={{ gap: space.md }}>
      <View style={{ backgroundColor: c.brandSoft, borderRadius: 12, padding: space.lg, gap: 4 }}>
        <T v="captionBold" tone="brand">TRẢ LỜI NGẮN</T><T v="sub" selectable>{q.shortAnswer}</T>
      </View>
      {stage >= 2 && q.detail?.trim() && <Card style={{ gap: space.sm }}><T v="captionBold" tone="tertiary">GIẢI THÍCH CHI TIẾT</T><MarkdownInline source={q.detail} /></Card>}
      {stage >= 3 && q.code && <CodeView text={q.code.text} lang={q.code.language} />}
      {stage >= 4 && q.followups.length > 0 && (
        <Card style={{ gap: space.sm }}><T v="captionBold" tone="tertiary">NGƯỜI PHỎNG VẤN CÓ THỂ HỎI TIẾP</T>
          {q.followups.map((f) => <T key={f}>•  {f}</T>)}</Card>)}
      {stage >= 5 && q.pitfalls.length > 0 && (
        <View style={{ backgroundColor: c.warningBg, borderRadius: 12, padding: space.lg, gap: space.sm }}>
          <T v="captionBold" tone="warning">CẠM BẪY THƯỜNG GẶP</T>{q.pitfalls.map((f) => <T key={f} tone="warning">•  {f}</T>)}</View>)}

      {!last && (
        <View style={{ flexDirection: 'row', gap: space.sm }}>
          <Button title={NEXT_LABEL[stages[idx + 1]]} onPress={advance} style={{ flex: 1 }} />
          <Button title="Hiện tất cả" variant="ghost" onPress={() => setIdx(stages.length - 1)} />
        </View>)}

      {q.article && onOpenArticle && (
        <Pressable accessibilityRole="link" onPress={() => onOpenArticle(q.article!.slug)}><T v="bold" tone="brand">Đọc bài chuyên sâu: {q.article.title}</T></Pressable>)}

      {onGrade && (
        <Card style={{ gap: space.sm }}>
          <T v="caption" tone="tertiary" style={{ textAlign: 'center' }}>{gradedLabel ?? 'Bạn nhớ câu này đến đâu?'}</T>
          <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space.sm }}>
            {GRADES.map((g) => (
              <Pressable key={g.grade} disabled={grading} accessibilityRole="button" accessibilityLabel={`${g.label}. ${g.hint}`} onPress={() => onGrade(g.grade)}
                style={({ pressed }) => ({ width: '48%', flexGrow: 1, paddingVertical: 10, borderRadius: 10, borderWidth: 1, borderColor: c.border, alignItems: 'center', opacity: grading ? 0.5 : pressed ? 0.7 : 1 })}>
                <T v="bold">{g.label}</T><T v="caption" tone="tertiary">{g.hint}</T>
              </Pressable>))}
          </View>
        </Card>)}
    </View>
  );
}
