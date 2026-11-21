import { useRef, useState } from 'react';
import { ScrollView, View } from 'react-native';
import type { Grade } from '../api/types';
import { useAuth } from '../lib/auth';
import { useGrade, useReviewQueue, useStopwatch } from '../lib/hooks';
import { GRADES, TOPICS, formatDue, topicName } from '../lib/labels';
import { useNav } from '../nav';
import { AnswerPanel } from '../components/AnswerPanel';
import { Button, Card, Chip, Empty, ErrorBox, LevelBadge, Loading, ProgressBar, Screen, T, space } from '../components/ui';

export function ReviewScreen() {
  const { user } = useAuth();
  const nav = useNav();
  const [topic, setTopic] = useState<string | undefined>();
  if (!user) {
    return <Screen title="Ôn tập" subtitle="Lặp lại ngắt quãng (SRS)">
      <Empty title="Đăng nhập để bắt đầu ôn tập" hint="Lịch ôn được tính riêng cho từng tài khoản." action={<Button title="Đăng nhập" variant="primary" onPress={() => nav.navigate('Login')} />} /></Screen>;
  }
  return <Session key={topic ?? 'all'} topic={topic} onTopic={setTopic} />;
}

function Session({ topic, onTopic }: { topic?: string; onTopic: (t?: string) => void }) {
  const nav = useNav();
  const queue = useReviewQueue(topic);
  const grade = useGrade();
  const [pos, setPos] = useState(0);
  const [tally, setTally] = useState<Record<Grade, number>>({ FORGOT: 0, HARD: 0, GOOD: 0, EASY: 0 });
  const [last, setLast] = useState<string | null>(null);
  const busy = useRef(false);
  const cards = queue.data?.cards ?? [];
  const card = cards[pos];
  const elapsed = useStopwatch(card?.question.id);

  const chips = (
    <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 8 }}>
      <Chip label="Tất cả" active={!topic} onPress={() => onTopic(undefined)} />
      {TOPICS.map((t) => <Chip key={t.slug} label={t.name} active={topic === t.slug} onPress={() => onTopic(t.slug)} />)}
    </ScrollView>);

  if (queue.isLoading) return <Screen title="Ôn tập">{chips}<Loading /></Screen>;
  if (queue.isError) return <Screen title="Ôn tập">{chips}<ErrorBox error={queue.error} onRetry={() => queue.refetch()} /></Screen>;
  if (cards.length === 0) {
    return <Screen title="Ôn tập">{chips}<Empty title="Không có thẻ nào cần ôn" hint="Bạn đã ôn hết thẻ đến hạn. Quay lại sau hoặc học thêm câu mới." action={<Button title="Xem câu hỏi" variant="primary" onPress={() => nav.navigate('Tabs')} />} /></Screen>;
  }
  if (pos >= cards.length) {
    return (
      <Screen title="Ôn tập">{chips}
        <Card style={{ alignItems: 'center', gap: space.md }}>
          <T v="header">Hoàn thành {cards.length} thẻ</T>
          <View style={{ flexDirection: 'row', gap: 8, alignSelf: 'stretch' }}>
            {GRADES.map((g) => <View key={g.grade} style={{ flex: 1, alignItems: 'center', paddingVertical: 8 }}><T v="header">{tally[g.grade]}</T><T v="caption" tone="tertiary">{g.label}</T></View>)}
          </View>
          <Button title="Ôn thêm" variant="primary" style={{ alignSelf: 'stretch' }} onPress={() => { setPos(0); setTally({ FORGOT: 0, HARD: 0, GOOD: 0, EASY: 0 }); queue.refetch(); }} />
          <Button title="Xem tiến độ" style={{ alignSelf: 'stretch' }} onPress={() => nav.navigate('Progress')} />
        </Card>
      </Screen>);
  }

  const onGrade = (g: Grade) => {
    if (busy.current) return;
    busy.current = true;
    grade.mutate({ id: card.question.id, grade: g, seconds: elapsed() }, {
      onSuccess: (r) => { setTally((t) => ({ ...t, [g]: t[g] + 1 })); setLast(`${formatDue(r.nextDueAt)} sẽ ôn lại`); setPos((p) => p + 1); },
      onSettled: () => { busy.current = false; },
    });
  };
  const q = card.question;
  return (
    <Screen title="Ôn tập">
      {chips}
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: 12 }}><View style={{ flex: 1 }}><ProgressBar value={pos} max={cards.length} /></View><T v="caption" tone="tertiary">{pos + 1}/{cards.length}</T></View>
      <Card style={{ gap: 8 }}>
        <View style={{ flexDirection: 'row', gap: 8, alignItems: 'center' }}><LevelBadge level={q.level} /><T v="captionBold" tone="subtext">{card.kind === 'NEW' ? 'Câu mới' : 'Đến hạn ôn'}</T></View>
        <T v="header">{q.title}</T><T v="caption" tone="tertiary">{topicName(q.topic)} · {q.subtopic}</T>
      </Card>
      {last && <T v="caption" tone="tertiary" style={{ textAlign: 'center' }}>Thẻ trước: {last}</T>}
      <AnswerPanel key={q.id} q={q} onGrade={onGrade} grading={grade.isPending} onOpenArticle={(slug) => nav.navigate('Article', { slug })} />
      {grade.isError && <ErrorBox error={grade.error} />}
    </Screen>
  );
}
