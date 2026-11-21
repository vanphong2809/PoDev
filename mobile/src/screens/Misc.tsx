import { useState, type ReactNode } from 'react';
import { RefreshControl, TextInput, View } from 'react-native';
import { useQueryClient } from '@tanstack/react-query';
import type { NativeStackScreenProps } from '@react-navigation/native-stack';
import { ApiError } from '../api/client';
import type { DayActivity } from '../api/types';
import { useAuth } from '../lib/auth';
import { useArticleList, useBookmarks, useProgress, useQuestionList, useToggleBookmark, useTopics } from '../lib/hooks';
import { LEVELS, TOPICS, topicName } from '../lib/labels';
import { useTheme, type ThemeMode } from '../lib/theme';
import { useNav, type RootStackParamList } from '../nav';
import { ArticleCard, QuestionRow } from '../components/Cards';
import { Async, Button, Card, Chip, Empty, LevelBadge, ProgressBar, Screen, Skeleton, T, space } from '../components/ui';

function Stat({ label, value, hint }: { label: string; value: string | number; hint?: string }) {
  return <Card style={{ flex: 1, minWidth: '45%', gap: 2 }}><T v="caption" tone="tertiary">{label}</T><T v="header">{value}</T>{hint && <T v="caption" tone="tertiary">{hint}</T>}</Card>;
}

function ActivityBars({ days }: { days: DayActivity[] }) {
  const { c } = useTheme();
  const max = Math.max(1, ...days.map((d) => d.reviews));
  const total = days.reduce((s, d) => s + d.reviews, 0);
  return (
    <View accessible accessibilityLabel={`${total} lượt ôn trong ${days.length} ngày gần nhất`}>
      <View style={{ flexDirection: 'row', alignItems: 'flex-end', height: 90, gap: 5 }}>
        {days.map((d) => <View key={d.date} style={{ flex: 1, height: `${d.reviews ? Math.max(6, (d.reviews / max) * 100) : 4}%`, backgroundColor: d.reviews ? c.brand : c.border, borderTopLeftRadius: 3, borderTopRightRadius: 3 }} />)}
      </View>
      <T v="caption" tone="tertiary" style={{ marginTop: 6 }}>{total} lượt ôn trong {days.length} ngày</T>
    </View>
  );
}

export function HomeScreen() {
  const nav = useNav();
  const { user } = useAuth();
  const qc = useQueryClient();
  const topics = useTopics();
  const p = useProgress();
  const info = new Map((topics.data ?? []).map((t) => [t.slug, t]));
  return (
    <Screen title={user ? `Xin chào, ${user.displayName}` : 'InterviewVault'} subtitle={user ? 'Hôm nay ôn gì?' : 'Chuẩn bị phỏng vấn Senior Java Backend'}
      refreshControl={<RefreshControl refreshing={false} onRefresh={() => qc.invalidateQueries()} />}
      actions={<Button title="Tìm" small onPress={() => nav.navigate('Search')} />}>
      {!user && (
        <Card style={{ gap: space.sm }}>
          <T v="sub" tone="brand">Đọc miễn phí, đăng nhập để theo dõi tiến độ</T>
          <T tone="subtext">Tạo tài khoản để lưu bài, tự chấm và nhận lịch ôn SRS.</T>
          <View style={{ flexDirection: 'row', gap: 8 }}><Button title="Tạo tài khoản" variant="primary" onPress={() => nav.navigate('Register')} style={{ flex: 1 }} /><Button title="Đăng nhập" onPress={() => nav.navigate('Login')} style={{ flex: 1 }} /></View>
        </Card>)}
      {user && <Async q={p}>{(d) => (
        <>
          <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space.md }}>
            <Stat label="Chuỗi ngày học" value={d.streakDays} hint={`Dài nhất ${d.longestStreakDays}`} /><Stat label="Đến hạn ôn" value={d.due} hint={`${d.newCount} câu chưa học`} />
            <Stat label="Thành thạo" value={`${d.mastered}/${d.totalQuestions}`} /><Stat label="Bài đã đọc" value={`${d.articlesRead}/${d.articlesTotal}`} />
          </View>
          <Card style={{ gap: space.md }}><T v="sub">14 ngày gần đây</T><ActivityBars days={d.last14Days} /></Card>
        </>)}</Async>}
      <T v="section">Chủ đề</T>
      {TOPICS.map((t) => (
        <Card key={t.slug} onPress={() => nav.navigate('Topic', { slug: t.slug })} style={{ gap: 2 }}>
          <T v="bold">{t.name}</T><T v="caption" tone="subtext" numberOfLines={1}>{t.blurb}</T>
          {topics.isLoading ? <Skeleton /> : <T v="caption" tone="tertiary">{info.get(t.slug)?.articleCount ?? 0} bài · {info.get(t.slug)?.questionCount ?? 0} câu hỏi</T>}
        </Card>))}
    </Screen>
  );
}

export function TopicScreen({ route, navigation }: NativeStackScreenProps<RootStackParamList, 'Topic'>) {
  const { slug } = route.params;
  const meta = TOPICS.find((t) => t.slug === slug);
  const topics = useTopics();
  const arts = useArticleList(slug);
  const qs = useQuestionList(slug);
  if (!meta) return <Screen><Empty title="Không tìm thấy chủ đề" /></Screen>;
  const info = topics.data?.find((t) => t.slug === slug);
  return (
    <Screen title={meta.name} subtitle={meta.blurb}>
      <Card style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space.md }}>
        {LEVELS.map((l) => <View key={l.slug} style={{ width: '46%', gap: 2 }}><T v="caption" tone="tertiary">{l.name}</T><T v="header">{info?.questionsByLevel[l.slug] ?? 0}</T><T v="caption" tone="tertiary">câu hỏi</T></View>)}
      </Card>
      <T v="section">Bài viết</T>
      <Async q={arts} empty={(d) => (d.items.length === 0 ? <T tone="tertiary">Chưa có bài viết.</T> : null)}>{(d) => <>{d.items.map((a) => <ArticleCard key={a.id} a={a} onPress={() => navigation.navigate('Article', { slug: a.slug })} />)}</>}</Async>
      <T v="section">Câu hỏi</T>
      <Async q={qs} empty={(d) => (d.items.length === 0 ? <T tone="tertiary">Chưa có câu hỏi.</T> : null)}>{(d) => <>{d.items.map((x) => <QuestionRow key={x.id} q={x} onPress={() => navigation.navigate('Question', { id: x.id })} />)}</>}</Async>
    </Screen>
  );
}

export function ProgressScreen() {
  const { user } = useAuth();
  const nav = useNav();
  const p = useProgress();
  if (!user) return <Screen title="Tiến độ"><Empty title="Đăng nhập để xem tiến độ" action={<Button title="Đăng nhập" variant="primary" onPress={() => nav.navigate('Login')} />} /></Screen>;
  return (
    <Screen title="Tiến độ" refreshControl={<RefreshControl refreshing={p.isRefetching} onRefresh={() => p.refetch()} />}>
      <Async q={p}>{(d) => (
        <>
          <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: space.md }}>
            <Stat label="Chuỗi hiện tại" value={`${d.streakDays} ngày`} /><Stat label="Chuỗi dài nhất" value={`${d.longestStreakDays} ngày`} />
            <Stat label="Ôn hôm nay" value={`${d.reviewsToday} thẻ`} /><Stat label="Đến hạn" value={`${d.due} thẻ`} />
          </View>
          <Card style={{ gap: space.sm }}><T v="sub">Tổng quan câu hỏi</T><T tone="subtext">{d.mastered} thành thạo · {d.learning} đang học · {d.newCount} chưa học</T><ProgressBar value={d.mastered} max={d.totalQuestions} /></Card>
          <Card style={{ gap: space.md }}><T v="sub">14 ngày gần đây</T><ActivityBars days={d.last14Days} /></Card>
          <T v="section">Theo chủ đề</T>
          {d.byTopic.map((t) => (
            <Card key={t.topic} onPress={() => nav.navigate('Topic', { slug: t.topic })} style={{ gap: 6 }}>
              <View style={{ flexDirection: 'row', justifyContent: 'space-between' }}><T v="bold">{t.name}</T><T v="caption" tone="tertiary">{t.mastered}/{t.totalQuestions}{t.due > 0 ? ` · ${t.due} đến hạn` : ''}</T></View>
              <ProgressBar value={t.mastered} max={t.totalQuestions} /></Card>))}
        </>)}</Async>
    </Screen>
  );
}

export function SavedScreen() {
  const { user } = useAuth();
  const nav = useNav();
  const b = useBookmarks();
  const toggle = useToggleBookmark();
  if (!user) return <Screen title="Đã lưu"><Empty title="Đăng nhập để xem mục đã lưu" action={<Button title="Đăng nhập" variant="primary" onPress={() => nav.navigate('Login')} />} /></Screen>;
  return (
    <Screen title="Đã lưu">
      <Async q={b} empty={(d) => (d.length === 0 ? <Empty title="Chưa lưu mục nào" hint="Chạm ☆ ở bài viết hoặc câu hỏi để lưu." /> : null)}>
        {(items) => <>{items.map((it) => (
          <Card key={`${it.type}-${it.id}`} onPress={() => (it.type === 'article' ? nav.navigate('Article', { slug: it.slug ?? '' }) : nav.navigate('Question', { id: it.id }))} style={{ gap: 6 }}>
            <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}><LevelBadge level={it.level} /><T v="caption" tone="tertiary" style={{ flex: 1 }}>{it.type === 'article' ? 'Bài viết' : 'Câu hỏi'} · {topicName(it.topic)}</T>
              <Button title="Bỏ lưu" variant="ghost" small onPress={() => toggle.mutate({ type: it.type, id: it.id, on: false })} /></View>
            <T v="bold">{it.title}</T></Card>))}</>}
      </Async>
    </Screen>
  );
}

export function MeScreen() {
  const { user, logout } = useAuth();
  const { mode, setMode } = useTheme();
  const nav = useNav();
  const MODES: { v: ThemeMode; label: string }[] = [{ v: 'light', label: 'Sáng' }, { v: 'dark', label: 'Tối' }, { v: 'system', label: 'Hệ thống' }];
  return (
    <Screen title="Tôi">
      {user ? (
        <Card style={{ gap: 2 }}><T v="sub">{user.displayName}</T><T tone="tertiary">{user.email}</T></Card>
      ) : (
        <Card style={{ gap: space.sm }}><T tone="subtext">Bạn chưa đăng nhập.</T>
          <View style={{ flexDirection: 'row', gap: 8 }}><Button title="Đăng nhập" variant="primary" onPress={() => nav.navigate('Login')} style={{ flex: 1 }} /><Button title="Đăng ký" onPress={() => nav.navigate('Register')} style={{ flex: 1 }} /></View></Card>)}
      <Card style={{ gap: space.sm }}>
        <Button title="Tiến độ" variant="ghost" onPress={() => nav.navigate('Progress')} />
        <Button title="Đã lưu" variant="ghost" onPress={() => nav.navigate('Saved')} />
        <Button title="Phỏng vấn thử" variant="ghost" onPress={() => nav.navigate('MockSetup')} />
      </Card>
      <Card style={{ gap: space.md }}><T v="bold">Giao diện</T>
        <View style={{ flexDirection: 'row', gap: 8 }}>{MODES.map((m) => <Chip key={m.v} label={m.label} active={mode === m.v} onPress={() => setMode(m.v)} />)}</View></Card>
      {user && <Button title="Đăng xuất" onPress={() => logout()} />}
    </Screen>
  );
}

export function AuthScreen({ route, navigation }: NativeStackScreenProps<RootStackParamList, 'Login' | 'Register'>) {
  const { c } = useTheme();
  const { login, register } = useAuth();
  const isLogin = route.name === 'Login';
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const [fields, setFields] = useState<Record<string, string>>({});

  const submit = async () => {
    setBusy(true); setErr(null); setFields({});
    try {
      if (isLogin) await login(email.trim(), password); else await register(email.trim(), password, name.trim());
      navigation.popToTop();
    } catch (x) {
      if (x instanceof ApiError) { setErr(x.message); setFields(x.fields ?? {}); } else setErr('Không kết nối được máy chủ.');
    } finally { setBusy(false); }
  };
  const input = { height: 46, borderRadius: 10, borderWidth: 1, borderColor: c.border, backgroundColor: c.card, color: c.text, paddingHorizontal: 12, fontSize: 16 } as const;
  const field = (label: string, el: ReactNode, error?: string) => <View style={{ gap: 6 }}><T v="bold">{label}</T>{el}{error && <T v="caption" tone="error">{error}</T>}</View>;

  return (
    <Screen title={isLogin ? 'Đăng nhập' : 'Tạo tài khoản'} subtitle={isLogin ? 'Tiếp tục việc ôn luyện của bạn.' : 'Lưu tiến độ, bài viết và lịch ôn tập.'}>
      {!isLogin && field('Tên hiển thị', <TextInput style={input} value={name} onChangeText={setName} autoComplete="name" maxLength={100} placeholderTextColor={c.tertiary} />, fields.displayName)}
      {field('Email', <TextInput style={input} value={email} onChangeText={setEmail} keyboardType="email-address" autoCapitalize="none" autoComplete="email" placeholderTextColor={c.tertiary} />, fields.email)}
      {field('Mật khẩu', <TextInput style={input} value={password} onChangeText={setPassword} secureTextEntry autoCapitalize="none" maxLength={72} autoComplete={isLogin ? 'current-password' : 'new-password'} placeholderTextColor={c.tertiary} />, fields.password)}
      {!isLogin && <T v="caption" tone="tertiary">Mật khẩu từ 8 đến 72 ký tự.</T>}
      {err && <View accessibilityRole="alert" style={{ backgroundColor: c.errorBg, borderRadius: 8, padding: 10 }}><T tone="error">{err}</T></View>}
      <Button title={isLogin ? 'Đăng nhập' : 'Đăng ký'} variant="primary" loading={busy} onPress={submit} />
      <Button title={isLogin ? 'Chưa có tài khoản? Đăng ký' : 'Đã có tài khoản? Đăng nhập'} variant="ghost" onPress={() => navigation.replace(isLogin ? 'Register' : 'Login')} />
    </Screen>
  );
}
