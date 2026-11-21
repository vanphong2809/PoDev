import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Modal, Pressable, ScrollView, View, type NativeScrollEvent, type NativeSyntheticEvent } from 'react-native';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { NativeStackScreenProps } from '@react-navigation/native-stack';
import { api, ApiError } from '../api/client';
import { useAuth } from '../lib/auth';
import { useArticle } from '../lib/hooks';
import { parseDoc } from '../lib/markdown';
import { topicName } from '../lib/labels';
import { useTheme } from '../lib/theme';
import type { RootStackParamList } from '../nav';
import { Markdown } from '../components/Markdown';
import { BookmarkButton, QuestionRow } from '../components/Cards';
import { ArticleCard } from '../components/Cards';
import { Button, Empty, ErrorBox, LevelBadge, Loading, ProgressBar, T, space } from '../components/ui';

type Props = NativeStackScreenProps<RootStackParamList, 'Article'>;

export function ArticleScreen({ route, navigation }: Props) {
  const { slug } = route.params;
  const { c } = useTheme();
  const ins = useSafeAreaInsets();
  const { user } = useAuth();
  const qc = useQueryClient();
  const q = useArticle(slug);
  const scroll = useRef<ScrollView>(null);
  const bodyY = useRef(0);
  const headingY = useRef<Record<string, number>>({});
  const [tocOpen, setTocOpen] = useState(false);
  const [progress, setProgress] = useState(0);
  const marked = useRef(false);

  const markRead = useMutation({
    mutationFn: () => api.markRead(slug),
    onSuccess: () => { for (const k of ['article', 'articles', 'progress']) qc.invalidateQueries({ queryKey: [k] }); },
  });
  const a = q.data;
  const doc = a ? parseDoc(a.bodyMd) : null;

  useLayoutEffect(() => {
    navigation.setOptions({
      title: '',
      headerRight: () => (
        <View style={{ flexDirection: 'row', alignItems: 'center', gap: 12 }}>
          {doc && doc.toc.length > 0 && <Pressable accessibilityRole="button" onPress={() => setTocOpen(true)} hitSlop={8}><T v="bold" tone="brand">Mục lục</T></Pressable>}
          {a && <BookmarkButton type="article" id={a.id} on={!!a.state?.bookmarked} />}
        </View>),
    });
  }, [navigation, a, doc?.toc.length]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => { marked.current = false; headingY.current = {}; }, [slug]);

  const onScroll = useCallback((e: NativeSyntheticEvent<NativeScrollEvent>) => {
    const { contentOffset, contentSize, layoutMeasurement } = e.nativeEvent;
    const max = contentSize.height - layoutMeasurement.height;
    setProgress(max > 0 ? Math.min(1, contentOffset.y / max) : 0);
    // Tự đánh dấu đã đọc khi gần cuối bài
    if (user && a && !a.state?.read && !marked.current && max > 0 && contentOffset.y >= max - 160) { marked.current = true; markRead.mutate(); }
  }, [user, a, markRead]);

  if (q.isLoading) return <View style={{ flex: 1, backgroundColor: c.bg }}><Loading /></View>;
  if (q.isError) {
    return <View style={{ flex: 1, backgroundColor: c.bg, padding: space.lg }}>
      {q.error instanceof ApiError && q.error.status === 404 ? <Empty title="Không tìm thấy bài viết" /> : <ErrorBox error={q.error} onRetry={() => q.refetch()} />}</View>;
  }
  if (!a || !doc) return null;

  const jump = (id: string) => {
    setTocOpen(false);
    const y = headingY.current[id];
    if (y != null) setTimeout(() => scroll.current?.scrollTo({ y: bodyY.current + y - 8, animated: true }), 250);
  };

  return (
    <View style={{ flex: 1, backgroundColor: c.bg }}>
      <View style={{ height: 3 }}><ProgressBar value={progress * 100} /></View>
      <ScrollView ref={scroll} onScroll={onScroll} scrollEventThrottle={64} contentContainerStyle={{ padding: space.lg, paddingBottom: 48 + ins.bottom, gap: space.lg }}>
        <View style={{ gap: space.sm }}>
          <View style={{ flexDirection: 'row', gap: 8, alignItems: 'center' }}><LevelBadge level={a.level} /><T v="caption" tone="tertiary" style={{ flex: 1 }}>{topicName(a.topic)} · {a.subtopic}</T></View>
          <T v="heading">{a.title}</T>
          <T v="sub" tone="subtext" style={{ fontWeight: '400' }}>{a.summary}</T>
          <T v="caption" tone="tertiary">{a.readTimeMin} phút đọc · cập nhật {new Date(a.updatedAt).toLocaleDateString('vi-VN')}</T>
        </View>

        <View onLayout={(e) => { bodyY.current = e.nativeEvent.layout.y; }}>
          <Markdown source={a.bodyMd} onHeading={(id, y) => { headingY.current[id] = y; }} />
        </View>

        {a.keyTakeaways.length > 0 && (
          <View style={{ backgroundColor: c.brandSoft, borderRadius: 12, padding: space.lg, gap: space.sm }}>
            <T v="section" tone="brand">Key takeaways</T>{a.keyTakeaways.map((k) => <T key={k}>•  {k}</T>)}
          </View>)}

        {user
          ? (a.state?.read ? <T v="bold" tone="success">✓ Bạn đã đọc bài này</T> : <Button title="Đánh dấu đã đọc" onPress={() => markRead.mutate()} loading={markRead.isPending} />)
          : <T tone="tertiary">Đăng nhập (tab Tôi) để lưu tiến độ đọc.</T>}

        {a.relatedQuestions.length > 0 && <View style={{ gap: space.md }}>
          <T v="section">Câu hỏi liên quan</T>
          {a.relatedQuestions.map((x) => <QuestionRow key={x.id} q={x} onPress={() => navigation.push('Question', { id: x.id })} />)}</View>}
        {a.relatedArticles.length > 0 && <View style={{ gap: space.md }}>
          <T v="section">Đọc tiếp</T>
          {a.relatedArticles.map((x) => <ArticleCard key={x.id} a={x} onPress={() => navigation.push('Article', { slug: x.slug })} />)}</View>}
      </ScrollView>

      <Modal visible={tocOpen} transparent animationType="slide" onRequestClose={() => setTocOpen(false)}>
        <Pressable style={{ flex: 1, backgroundColor: '#00000066' }} onPress={() => setTocOpen(false)} accessibilityLabel="Đóng mục lục" />
        <View style={{ backgroundColor: c.card, borderTopLeftRadius: 16, borderTopRightRadius: 16, maxHeight: '65%', paddingBottom: ins.bottom }}>
          <View style={{ padding: space.lg, flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' }}>
            <T v="section">Mục lục</T><Button title="Đóng" variant="ghost" small onPress={() => setTocOpen(false)} /></View>
          <ScrollView contentContainerStyle={{ paddingHorizontal: space.lg, paddingBottom: space.lg }}>
            {doc.toc.map((t) => (
              <Pressable key={t.id} accessibilityRole="button" onPress={() => jump(t.id)} style={{ paddingVertical: 10, paddingLeft: t.level === 3 ? 18 : 0 }}>
                <T v={t.level === 3 ? 'body' : 'bold'} tone={t.level === 3 ? 'subtext' : 'text'}>{t.text}</T></Pressable>))}
          </ScrollView>
        </View>
      </Modal>
    </View>
  );
}
