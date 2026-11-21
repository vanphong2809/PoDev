import { useState } from 'react';
import { FlatList, RefreshControl, ScrollView, TextInput, View } from 'react-native';
import { useQuery } from '@tanstack/react-query';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { api } from '../api/client';
import { useDebounced, useInfinitePage } from '../lib/hooks';
import { LEVELS, TOPICS, levelName, topicName } from '../lib/labels';
import { useTheme } from '../lib/theme';
import { useNav } from '../nav';
import { ArticleCard, QuestionRow } from '../components/Cards';
import { Button, Chip, Empty, ErrorBox, Loading, T, Card, space } from '../components/ui';

function Filters({ q, setQ, topic, setTopic, level, setLevel, frequent, setFrequent, title, hint }: {
  q: string; setQ: (v: string) => void; topic?: string; setTopic: (v?: string) => void; level?: string; setLevel: (v?: string) => void;
  frequent?: boolean; setFrequent?: (v: boolean) => void; title: string; hint: string;
}) {
  const { c } = useTheme();
  return (
    <View style={{ gap: space.md, paddingBottom: space.md }}>
      <View><T v="heading">{title}</T><T tone="subtext">{hint}</T></View>
      <TextInput value={q} onChangeText={setQ} placeholder="Tìm theo tiêu đề…" placeholderTextColor={c.tertiary} accessibilityLabel="Tìm kiếm" returnKeyType="search"
        style={{ height: 44, borderRadius: 10, borderWidth: 1, borderColor: c.border, backgroundColor: c.card, color: c.text, paddingHorizontal: 12, fontSize: 15 }} />
      <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 8 }}>
        <Chip label="Tất cả chủ đề" active={!topic} onPress={() => setTopic(undefined)} />
        {TOPICS.map((t) => <Chip key={t.slug} label={t.name} active={topic === t.slug} onPress={() => setTopic(t.slug)} />)}
      </ScrollView>
      <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 8 }}>
        <Chip label="Mọi cấp độ" active={!level} onPress={() => setLevel(undefined)} />
        {LEVELS.map((l) => <Chip key={l.slug} label={l.name} active={level === l.slug} onPress={() => setLevel(l.slug)} />)}
        {setFrequent && <Chip label="Hay hỏi" active={!!frequent} onPress={() => setFrequent(!frequent)} />}
      </ScrollView>
    </View>
  );
}

function ListFooter({ more, loading, onMore }: { more: boolean; loading: boolean; onMore: () => void }) {
  if (loading) return <Loading />;
  return more ? <Button title="Tải thêm" onPress={onMore} style={{ marginTop: space.sm }} /> : null;
}

export function ArticlesScreen() {
  const nav = useNav();
  const { c } = useTheme();
  const ins = useSafeAreaInsets();
  const [text, setText] = useState('');
  const q = useDebounced(text.trim(), 350) || undefined;
  const [topic, setTopic] = useState<string | undefined>();
  const [level, setLevel] = useState<string | undefined>();
  const list = useInfinitePage(['articles', topic, level, q], (page) => api.articles({ topic, level, q, page, size: 10, sort: 'level' }));

  return (
    <FlatList style={{ backgroundColor: c.bg }} contentContainerStyle={{ padding: space.lg, gap: space.md, paddingBottom: 24 + ins.bottom }}
      data={list.items} keyExtractor={(a) => a.id} keyboardShouldPersistTaps="handled"
      refreshControl={<RefreshControl refreshing={list.isRefetching && !list.isFetchingNextPage} onRefresh={() => list.refetch()} />}
      ListHeaderComponent={<Filters q={text} setQ={setText} topic={topic} setTopic={setTopic} level={level} setLevel={setLevel} title="Bài viết" hint="Đọc để hiểu bản chất, sau đó luyện bằng câu hỏi." />}
      renderItem={({ item }) => <ArticleCard a={item} onPress={() => nav.navigate('Article', { slug: item.slug })} />}
      ListEmptyComponent={list.isLoading ? <Loading /> : list.isError ? <ErrorBox error={list.error} onRetry={() => list.refetch()} /> : <Empty title="Không có bài viết phù hợp" hint="Thử bỏ bớt bộ lọc." />}
      ListFooterComponent={<ListFooter more={!!list.hasNextPage} loading={list.isFetchingNextPage} onMore={() => list.fetchNextPage()} />} />
  );
}

export function QuestionsScreen() {
  const nav = useNav();
  const { c } = useTheme();
  const ins = useSafeAreaInsets();
  const [text, setText] = useState('');
  const q = useDebounced(text.trim(), 350) || undefined;
  const [topic, setTopic] = useState<string | undefined>();
  const [level, setLevel] = useState<string | undefined>();
  const [frequent, setFrequent] = useState(false);
  const list = useInfinitePage(['questions', topic, level, q, frequent], (page) => api.questions({ topic, level, q, frequent: frequent || undefined, page, size: 20, sort: 'frequent' }));

  return (
    <FlatList style={{ backgroundColor: c.bg }} contentContainerStyle={{ padding: space.lg, gap: space.md, paddingBottom: 24 + ins.bottom }}
      data={list.items} keyExtractor={(x) => x.id} keyboardShouldPersistTaps="handled"
      refreshControl={<RefreshControl refreshing={list.isRefetching && !list.isFetchingNextPage} onRefresh={() => list.refetch()} />}
      ListHeaderComponent={<>
        <Filters q={text} setQ={setText} topic={topic} setTopic={setTopic} level={level} setLevel={setLevel} frequent={frequent} setFrequent={setFrequent} title="Câu hỏi" hint="Tự trả lời trước, xem đáp án sau, rồi tự chấm." />
        <Button title="Phỏng vấn thử" variant="primary" onPress={() => nav.navigate('MockSetup')} style={{ marginBottom: space.sm }} />
        {!list.isLoading && !list.isError && <T v="caption" tone="tertiary">{list.total} câu hỏi</T>}
      </>}
      renderItem={({ item }) => <QuestionRow q={item} onPress={() => nav.navigate('Question', { id: item.id })} />}
      ListEmptyComponent={list.isLoading ? <Loading /> : list.isError ? <ErrorBox error={list.error} onRetry={() => list.refetch()} /> : <Empty title="Không có câu hỏi phù hợp" hint="Thử bỏ bớt bộ lọc." />}
      ListFooterComponent={<ListFooter more={!!list.hasNextPage} loading={list.isFetchingNextPage} onMore={() => list.fetchNextPage()} />} />
  );
}

export function SearchScreen() {
  const nav = useNav();
  const { c } = useTheme();
  const [text, setText] = useState('');
  const dq = useDebounced(text.trim(), 300);
  const res = useQuery({ queryKey: ['search', dq], queryFn: ({ signal }) => api.search(dq, signal), enabled: dq.length >= 2, staleTime: 60_000 });
  const a = res.data?.articles ?? [];
  const qs = res.data?.questions ?? [];

  return (
    <ScrollView style={{ backgroundColor: c.bg }} keyboardShouldPersistTaps="handled" contentContainerStyle={{ padding: space.lg, gap: space.md }}>
      <TextInput autoFocus value={text} onChangeText={setText} placeholder="Tìm bài viết hoặc câu hỏi…" placeholderTextColor={c.tertiary} accessibilityLabel="Từ khoá"
        style={{ height: 48, borderRadius: 10, borderWidth: 1, borderColor: c.border, backgroundColor: c.card, color: c.text, paddingHorizontal: 12, fontSize: 16 }} />
      {dq.length < 2 && <T tone="tertiary" style={{ textAlign: 'center' }}>Nhập ít nhất 2 ký tự.</T>}
      {res.isFetching && <Loading />}
      {res.isError && <ErrorBox error={res.error} onRetry={() => res.refetch()} />}
      {dq.length >= 2 && !res.isFetching && !res.isError && a.length + qs.length === 0 && <Empty title={`Không có kết quả cho “${dq}”`} />}
      {a.length > 0 && <T v="section">Bài viết</T>}
      {a.map((x) => <Card key={x.id} onPress={() => nav.navigate('Article', { slug: x.slug })}><T v="bold">{x.title}</T><T v="caption" tone="tertiary">{topicName(x.topic)} · {levelName(x.level)}</T></Card>)}
      {qs.length > 0 && <T v="section">Câu hỏi</T>}
      {qs.map((x) => <Card key={x.id} onPress={() => nav.navigate('Question', { id: x.id })}><T v="bold">{x.title}</T><T v="caption" tone="tertiary">{topicName(x.topic)} · {levelName(x.level)}</T></Card>)}
    </ScrollView>
  );
}
