import { useEffect, useRef, useState } from 'react';
import { Pressable, ScrollView, Switch, View } from 'react-native';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { NativeStackScreenProps } from '@react-navigation/native-stack';
import { api, ApiError } from '../api/client';
import type { Grade, LevelSlug, MockItem, TopicSlug } from '../api/types';
import { useAuth } from '../lib/auth';
import { useMockHistory, useStopwatch } from '../lib/hooks';
import { LEVELS, TOPICS, formatSeconds, gradeName, levelName, topicName } from '../lib/labels';
import { useTheme } from '../lib/theme';
import { useNav, type RootStackParamList } from '../nav';
import { AnswerPanel } from '../components/AnswerPanel';
import { Button, Card, Chip, Empty, ErrorBox, LevelBadge, Loading, ProgressBar, Screen, T, space } from '../components/ui';

const COUNTS = [5, 10, 15, 20];

function NeedLogin() {
  const nav = useNav();
  return <Screen title="Phỏng vấn thử"><Empty title="Đăng nhập để phỏng vấn thử" hint="Kết quả mỗi phiên được lưu để theo dõi tiến bộ." action={<Button title="Đăng nhập" variant="primary" onPress={() => nav.navigate('Login')} />} /></Screen>;
}

export function MockSetupScreen() {
  const { user } = useAuth();
  const nav = useNav();
  const [topic, setTopic] = useState<TopicSlug | undefined>();
  const [level, setLevel] = useState<LevelSlug | undefined>();
  const [count, setCount] = useState(10);
  const [frequentOnly, setFrequentOnly] = useState(false);
  const history = useMockHistory();
  const create = useMutation({
    mutationFn: () => api.createMock({ topic: topic ?? null, level: level ?? null, frequentOnly, count }),
    onSuccess: (s) => nav.navigate('MockRun', { id: s.id }),
  });
  if (!user) return <NeedLogin />;

  return (
    <Screen title="Phỏng vấn thử" subtitle="Hỏi đáp ngẫu nhiên, tự chấm, có điểm tổng kết.">
      <Card style={{ gap: space.lg }}>
        <View style={{ gap: 8 }}><T v="bold">Chủ đề</T>
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 8 }}>
            <Chip label="Tất cả" active={!topic} onPress={() => setTopic(undefined)} />
            {TOPICS.map((t) => <Chip key={t.slug} label={t.name} active={topic === t.slug} onPress={() => setTopic(t.slug)} />)}</ScrollView></View>
        <View style={{ gap: 8 }}><T v="bold">Cấp độ</T>
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 8 }}>
            <Chip label="Mọi cấp độ" active={!level} onPress={() => setLevel(undefined)} />
            {LEVELS.map((l) => <Chip key={l.slug} label={l.name} active={level === l.slug} onPress={() => setLevel(l.slug)} />)}</ScrollView></View>
        <View style={{ gap: 8 }}><T v="bold">Số câu</T><View style={{ flexDirection: 'row', gap: 8 }}>{COUNTS.map((c) => <Chip key={c} label={`${c}`} active={count === c} onPress={() => setCount(c)} />)}</View></View>
        <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' }}><T>Chỉ câu hay hỏi</T><Switch value={frequentOnly} onValueChange={setFrequentOnly} /></View>
        {create.isError && <ErrorBox error={create.error} />}
        <Button title="Bắt đầu" variant="primary" loading={create.isPending} onPress={() => create.mutate()} />
      </Card>

      <T v="section" style={{ marginTop: space.sm }}>Phiên gần đây</T>
      {history.isLoading ? <Loading /> : history.isError ? <ErrorBox error={history.error} onRetry={() => history.refetch()} />
        : !history.data?.length ? <T tone="tertiary">Chưa có phiên nào.</T>
        : history.data.map((h) => (
          <Card key={h.id} onPress={() => nav.navigate(h.status === 'FINISHED' ? 'MockResult' : 'MockRun', { id: h.id })} style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' }}>
            <View style={{ flex: 1 }}><T v="bold" numberOfLines={1}>{h.topic ? topicName(h.topic) : 'Tất cả chủ đề'}{h.level ? ` · ${levelName(h.level)}` : ''}</T>
              <T v="caption" tone="tertiary">{new Date(h.startedAt).toLocaleDateString('vi-VN')} · {h.answered}/{h.totalQuestions} câu</T></View>
            <T v="sub" tone="brand">{h.status === 'FINISHED' && h.scorePercent != null ? `${h.scorePercent}%` : 'Tiếp tục'}</T>
          </Card>))}
    </Screen>
  );
}

export function MockRunScreen({ route, navigation }: NativeStackScreenProps<RootStackParamList, 'MockRun'>) {
  const { id } = route.params;
  const { user } = useAuth();
  const { c } = useTheme();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['mock', id, user?.id], queryFn: () => api.mock(id), enabled: !!user, staleTime: Infinity });
  const [pos, setPos] = useState<number | null>(null);
  const [answers, setAnswers] = useState<Record<string, Grade>>({});
  const busy = useRef(false);
  const items: MockItem[] = q.data?.items ?? [];

  useEffect(() => {
    if (q.data && pos === null) {
      if (q.data.status === 'FINISHED') { navigation.replace('MockResult', { id }); return; }
      const first = q.data.items.findIndex((i) => i.grade == null);
      setPos(first < 0 ? 0 : first);
    }
  }, [q.data, pos, navigation, id]);

  const cur = pos != null ? items[pos] : undefined;
  const elapsed = useStopwatch(cur?.question.id);
  const answer = useMutation({ mutationFn: ({ qid, grade, sec }: { qid: string; grade: Grade; sec: number }) => api.answerMock(id, qid, grade, sec) });
  const finish = useMutation({
    mutationFn: () => api.finishMock(id),
    onSuccess: (r) => {
      qc.setQueryData(['mock-result', id, user?.id], r);
      for (const k of ['mock-history', 'progress', 'questions', 'question']) qc.invalidateQueries({ queryKey: [k] });
      navigation.replace('MockResult', { id });
    },
  });

  if (!user) return <NeedLogin />;
  if (q.isLoading || (q.data && pos === null)) return <Screen><Loading /></Screen>;
  if (q.isError) return <Screen>{q.error instanceof ApiError && q.error.status === 404 ? <Empty title="Không tìm thấy phiên" /> : <ErrorBox error={q.error} onRetry={() => q.refetch()} />}</Screen>;
  if (!cur || pos == null) return null;

  const gradeOf = (i: MockItem) => answers[i.question.id] ?? i.grade;
  const answered = items.filter((i) => gradeOf(i) != null).length;
  const isLast = pos >= items.length - 1;
  const onGrade = (g: Grade) => {
    if (busy.current) return;
    busy.current = true;
    answer.mutate({ qid: cur.question.id, grade: g, sec: elapsed() }, {
      onSuccess: () => { setAnswers((a) => ({ ...a, [cur.question.id]: g })); if (!isLast) setPos(pos + 1); },
      onSettled: () => { busy.current = false; },
    });
  };

  return (
    <Screen>
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: 12 }}><View style={{ flex: 1 }}><ProgressBar value={answered} max={items.length} /></View><T v="caption" tone="tertiary">Đã trả lời {answered}/{items.length}</T></View>
      <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 6 }}>
        {items.map((it, i) => (
          <Pressable key={it.question.id} accessibilityRole="button" accessibilityLabel={`Câu ${i + 1}${gradeOf(it) ? ' đã trả lời' : ''}`} onPress={() => setPos(i)}
            style={{ width: 34, height: 34, borderRadius: 8, alignItems: 'center', justifyContent: 'center', borderWidth: 1,
              backgroundColor: i === pos ? c.brand : gradeOf(it) ? c.brandSoft : c.card, borderColor: i === pos ? c.brand : c.border }}>
            <T v="captionBold" style={{ color: i === pos ? c.onBrand : c.subtext }}>{i + 1}</T></Pressable>))}
      </ScrollView>
      <Card style={{ gap: 8 }}>
        <View style={{ flexDirection: 'row', gap: 8, alignItems: 'center' }}><T v="captionBold" tone="brand">Câu {pos + 1}/{items.length}</T><LevelBadge level={cur.question.level} /></View>
        <T v="header">{cur.question.title}</T>
        <T v="caption" tone="tertiary">{topicName(cur.question.topic)} · gợi ý {formatSeconds(cur.question.estimatedSeconds)}</T>
        {gradeOf(cur) && <T v="bold" tone="success">Bạn đã chấm: {gradeName(gradeOf(cur)!)} (chấm lại sẽ ghi đè)</T>}
      </Card>
      <AnswerPanel key={cur.question.id} q={cur.question} onGrade={onGrade} grading={answer.isPending} />
      {answer.isError && <ErrorBox error={answer.error} />}
      <View style={{ flexDirection: 'row', justifyContent: 'space-between', gap: 8 }}>
        <Button title="Câu trước" variant="ghost" disabled={pos === 0} onPress={() => setPos(pos - 1)} />
        {!isLast && <Button title="Bỏ qua" variant="ghost" onPress={() => setPos(pos + 1)} />}
      </View>
      <Button title="Kết thúc & xem điểm" variant={isLast ? 'primary' : 'secondary'} loading={finish.isPending} onPress={() => finish.mutate()} />
      {finish.isError && <ErrorBox error={finish.error} />}
    </Screen>
  );
}

export function MockResultScreen({ route }: NativeStackScreenProps<RootStackParamList, 'MockResult'>) {
  const { id } = route.params;
  const { user } = useAuth();
  const nav = useNav();
  const q = useQuery({ queryKey: ['mock-result', id, user?.id], queryFn: () => api.finishMock(id), enabled: !!user, staleTime: Infinity });
  if (!user) return <NeedLogin />;
  if (q.isLoading) return <Screen><Loading /></Screen>;
  if (q.isError) return <Screen>{q.error instanceof ApiError && q.error.status === 404 ? <Empty title="Không tìm thấy kết quả" /> : <ErrorBox error={q.error} onRetry={() => q.refetch()} />}</Screen>;
  const r = q.data;
  if (!r) return null;
  const tone = r.scorePercent >= 75 ? 'success' : r.scorePercent >= 50 ? 'warning' : 'error';

  return (
    <Screen title="Kết quả">
      <Card style={{ alignItems: 'center', gap: 4 }}>
        <T tone={tone} style={{ fontSize: 56, lineHeight: 62, fontWeight: '700' }}>{r.scorePercent}%</T>
        <T tone="subtext" style={{ textAlign: 'center' }}>Trả lời {r.answered}/{r.totalQuestions} câu · TB {formatSeconds(r.averageSeconds)}/câu</T>
        {r.answered < r.totalQuestions && <T v="caption" tone="tertiary">Câu bỏ qua được tính 0 điểm.</T>}
      </Card>
      {r.byTopic.length > 0 && <><T v="section">Theo chủ đề</T>
        <Card style={{ gap: space.md }}>{r.byTopic.map((t) => (
          <View key={t.topic} style={{ gap: 4 }}><View style={{ flexDirection: 'row', justifyContent: 'space-between' }}><T>{t.name}</T><T tone="subtext">{t.scorePercent}% · {t.answered} câu</T></View><ProgressBar value={t.scorePercent} /></View>))}</Card></>}
      <T v="section">Cần ôn lại</T>
      {r.weakQuestions.length === 0 ? <T tone="tertiary">Không có câu nào yếu. Rất tốt!</T>
        : r.weakQuestions.map((w) => (
          <Card key={w.id} onPress={() => nav.navigate('Question', { id: w.id })} style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
            <View style={{ flex: 1 }}><T v="bold" numberOfLines={2}>{w.title}</T><T v="caption" tone="tertiary">{topicName(w.topic)}</T></View><T v="captionBold" tone="error">{gradeName(w.grade)}</T></Card>))}
      <Button title="Phiên mới" variant="primary" onPress={() => nav.replace('MockSetup')} />
    </Screen>
  );
}
