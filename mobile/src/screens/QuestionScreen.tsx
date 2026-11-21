import { useState } from 'react';
import { View } from 'react-native';
import type { NativeStackScreenProps } from '@react-navigation/native-stack';
import { ApiError } from '../api/client';
import type { Grade } from '../api/types';
import { useAuth } from '../lib/auth';
import { useGrade, useQuestion, useStopwatch } from '../lib/hooks';
import { formatDue, formatSeconds, gradeName, topicName } from '../lib/labels';
import type { RootStackParamList } from '../nav';
import { AnswerPanel } from '../components/AnswerPanel';
import { BookmarkButton } from '../components/Cards';
import { Empty, ErrorBox, LevelBadge, Loading, MasteryBadge, Screen, T, space } from '../components/ui';

export function QuestionScreen({ route, navigation }: NativeStackScreenProps<RootStackParamList, 'Question'>) {
  const { id } = route.params;
  const { user } = useAuth();
  const q = useQuestion(id);
  const grade = useGrade();
  const elapsed = useStopwatch(id);
  const [result, setResult] = useState<string | null>(null);

  if (q.isLoading) return <Screen><Loading /></Screen>;
  if (q.isError) return <Screen>{q.error instanceof ApiError && q.error.status === 404 ? <Empty title="Không tìm thấy câu hỏi" /> : <ErrorBox error={q.error} onRetry={() => q.refetch()} />}</Screen>;
  const d = q.data;
  if (!d) return null;

  const onGrade = (g: Grade) => grade.mutate({ id: d.id, grade: g, seconds: elapsed() }, {
    onSuccess: (r) => setResult(`Đã chấm “${gradeName(g)}” — ${formatDue(r.nextDueAt)} sẽ ôn lại.`),
  });

  return (
    <Screen>
      <View style={{ gap: space.sm }}>
        <View style={{ flexDirection: 'row', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
          <LevelBadge level={d.level} />{d.frequent && <T v="captionBold" tone="warning">Hay hỏi</T>}{d.state && <MasteryBadge mastery={d.state.mastery} />}
          <View style={{ flex: 1 }} /><BookmarkButton type="question" id={d.id} on={!!d.state?.bookmarked} />
        </View>
        <T v="header">{d.title}</T>
        <T v="caption" tone="tertiary">{topicName(d.topic)} · {d.subtopic} · gợi ý {formatSeconds(d.estimatedSeconds)}</T>
      </View>
      <AnswerPanel q={d} onGrade={user ? onGrade : undefined} grading={grade.isPending} gradedLabel={result} onOpenArticle={(slug) => navigation.navigate('Article', { slug })} />
      {grade.isError && <ErrorBox error={grade.error} />}
      {!user && <T tone="subtext">Đăng nhập (tab Tôi) để tự chấm điểm và nhận lịch ôn tập cho câu hỏi này.</T>}
    </Screen>
  );
}
