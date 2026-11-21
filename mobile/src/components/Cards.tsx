import { Pressable, View } from 'react-native';
import type { ArticleSummary, QuestionSummary } from '../api/types';
import { formatSeconds, topicName } from '../lib/labels';
import { useAuth } from '../lib/auth';
import { useToggleBookmark } from '../lib/hooks';
import { useTheme } from '../lib/theme';
import { Card, LevelBadge, MasteryBadge, T } from './ui';

export function BookmarkButton({ type, id, on }: { type: 'article' | 'question'; id: string; on: boolean }) {
  const { user } = useAuth();
  const { c } = useTheme();
  const m = useToggleBookmark();
  if (!user) return null;
  return (
    <Pressable accessibilityRole="button" accessibilityLabel={on ? 'Bỏ lưu' : 'Lưu lại'} accessibilityState={{ selected: on }} hitSlop={10} disabled={m.isPending}
      onPress={() => m.mutate({ type, id, on: !on })} style={{ padding: 4 }}>
      <T v="sub" style={{ color: on ? c.brand : c.tertiary }}>{on ? '★' : '☆'}</T>
    </Pressable>
  );
}

export function ArticleCard({ a, onPress }: { a: ArticleSummary; onPress: () => void }) {
  return (
    <Card onPress={onPress} style={{ gap: 6 }}>
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
        <LevelBadge level={a.level} /><T v="caption" tone="tertiary" numberOfLines={1} style={{ flex: 1 }}>{topicName(a.topic)} · {a.subtopic}</T>
        <BookmarkButton type="article" id={a.id} on={!!a.state?.bookmarked} />
      </View>
      <T v="sub">{a.title}</T>
      <T tone="subtext" numberOfLines={2}>{a.summary}</T>
      <T v="caption" tone="tertiary">{a.readTimeMin} phút đọc{a.state?.read ? ' · ✓ Đã đọc' : ''}</T>
    </Card>
  );
}

export function QuestionRow({ q, onPress }: { q: QuestionSummary; onPress: () => void }) {
  return (
    <Card onPress={onPress} style={{ gap: 6 }}>
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
        <LevelBadge level={q.level} />
        {q.frequent && <T v="captionBold" tone="warning">Hay hỏi</T>}
        {q.state && q.state.mastery !== 'NEW' && <MasteryBadge mastery={q.state.mastery} />}
        <View style={{ flex: 1 }} /><BookmarkButton type="question" id={q.id} on={!!q.state?.bookmarked} />
      </View>
      <T v="bold">{q.title}</T>
      <T v="caption" tone="tertiary">{topicName(q.topic)} · {q.subtopic} · {formatSeconds(q.estimatedSeconds)}</T>
    </Card>
  );
}
