import { type ReactElement, type ReactNode } from 'react';
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, Text, View, type StyleProp, type TextStyle, type ViewStyle, type RefreshControlProps } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { LevelSlug, Mastery } from '../api/types';
import { levelName, MASTERY_LABEL } from '../lib/labels';
import { ApiError } from '../api/client';
import { useTheme } from '../lib/theme';

export const space = { xs: 4, sm: 8, md: 12, lg: 16, xl: 24 };

type Variant = 'heading' | 'header' | 'section' | 'sub' | 'body' | 'bold' | 'caption' | 'captionBold';
const TYPE: Record<Variant, TextStyle> = {
  heading: { fontSize: 28, lineHeight: 34, fontWeight: '700', letterSpacing: -0.4 },
  header: { fontSize: 22, lineHeight: 30, fontWeight: '600', letterSpacing: -0.3 },
  section: { fontSize: 18, lineHeight: 26, fontWeight: '600' },
  sub: { fontSize: 16, lineHeight: 24, fontWeight: '600' },
  body: { fontSize: 15, lineHeight: 22, fontWeight: '400' },
  bold: { fontSize: 15, lineHeight: 22, fontWeight: '600' },
  caption: { fontSize: 12, lineHeight: 16, fontWeight: '400' },
  captionBold: { fontSize: 12, lineHeight: 16, fontWeight: '600' },
};

export function T({ v = 'body', tone = 'text', style, children, numberOfLines, selectable }: {
  v?: Variant; tone?: 'text' | 'subtext' | 'tertiary' | 'brand' | 'success' | 'warning' | 'error'; style?: StyleProp<TextStyle>; children: ReactNode; numberOfLines?: number; selectable?: boolean;
}) {
  const { c } = useTheme();
  const color = { text: c.text, subtext: c.subtext, tertiary: c.tertiary, brand: c.brandText, success: c.success, warning: c.warning, error: c.error }[tone];
  return <Text selectable={selectable} numberOfLines={numberOfLines} style={[TYPE[v], { color }, style]}>{children}</Text>;
}

/** Màn hình cuộn có safe-area; `header` hiển thị tiêu đề lớn. */
export function Screen({ children, title, subtitle, actions, refreshControl, padBottom = 24 }: {
  children: ReactNode; title?: string; subtitle?: string; actions?: ReactNode; refreshControl?: ReactElement<RefreshControlProps>; padBottom?: number;
}) {
  const { c } = useTheme();
  const ins = useSafeAreaInsets();
  return (
    <ScrollView style={{ backgroundColor: c.bg }} refreshControl={refreshControl} keyboardShouldPersistTaps="handled"
      contentContainerStyle={{ padding: space.lg, paddingTop: space.lg + (title ? 0 : 0), paddingBottom: padBottom + ins.bottom, gap: space.md }}>
      {title && (
        <View style={{ flexDirection: 'row', alignItems: 'flex-end', justifyContent: 'space-between', gap: space.md }}>
          <View style={{ flex: 1 }}><T v="heading">{title}</T>{subtitle && <T tone="subtext" style={{ marginTop: 2 }}>{subtitle}</T>}</View>
          {actions}
        </View>
      )}
      {children}
    </ScrollView>
  );
}

export function Card({ children, style, onPress }: { children: ReactNode; style?: StyleProp<ViewStyle>; onPress?: () => void }) {
  const { c } = useTheme();
  const base: ViewStyle = { backgroundColor: c.card, borderColor: c.border, borderWidth: StyleSheet.hairlineWidth * 2, borderRadius: 12, padding: space.lg };
  if (onPress) return <Pressable accessibilityRole="button" onPress={onPress} style={({ pressed }) => [base, pressed && { opacity: 0.7 }, style]}>{children}</Pressable>;
  return <View style={[base, style]}>{children}</View>;
}

export function Button({ title, onPress, variant = 'secondary', loading, disabled, style, small }: {
  title: string; onPress: () => void; variant?: 'primary' | 'secondary' | 'ghost'; loading?: boolean; disabled?: boolean; style?: StyleProp<ViewStyle>; small?: boolean;
}) {
  const { c } = useTheme();
  const bg = variant === 'primary' ? c.brand : variant === 'secondary' ? c.card : 'transparent';
  const fg = variant === 'primary' ? c.onBrand : c.text;
  const off = disabled || loading;
  return (
    <Pressable accessibilityRole="button" accessibilityState={{ disabled: !!off, busy: !!loading }} disabled={off} onPress={onPress}
      style={({ pressed }) => [{ height: small ? 36 : 46, paddingHorizontal: space.lg, borderRadius: 8, alignItems: 'center', justifyContent: 'center', flexDirection: 'row', gap: 8,
        backgroundColor: bg, borderWidth: variant === 'secondary' ? 1 : 0, borderColor: c.border, opacity: off ? 0.5 : pressed ? 0.8 : 1 }, style]}>
      {loading && <ActivityIndicator size="small" color={fg} />}
      <Text style={{ color: fg, fontSize: small ? 14 : 15, fontWeight: '600' }}>{title}</Text>
    </Pressable>
  );
}

export function Chip({ label, active, onPress }: { label: string; active: boolean; onPress: () => void }) {
  const { c } = useTheme();
  return (
    <Pressable accessibilityRole="button" accessibilityState={{ selected: active }} onPress={onPress}
      style={{ height: 34, paddingHorizontal: 14, borderRadius: 17, justifyContent: 'center', borderWidth: 1,
        backgroundColor: active ? c.brand : c.card, borderColor: active ? c.brand : c.border }}>
      <Text style={{ color: active ? c.onBrand : c.subtext, fontSize: 14 }}>{label}</Text>
    </Pressable>
  );
}

export function Pill({ label, bg, fg }: { label: string; bg: string; fg: string }) {
  return <View style={{ backgroundColor: bg, paddingHorizontal: 8, paddingVertical: 2, borderRadius: 10, alignSelf: 'flex-start' }}><Text style={{ color: fg, fontSize: 12, fontWeight: '600' }}>{label}</Text></View>;
}
export function LevelBadge({ level }: { level: LevelSlug }) {
  const { c } = useTheme();
  const m: Record<LevelSlug, [string, string]> = { basic: [c.successBg, c.success], intermediate: [c.infoBg, c.info], advanced: [c.warningBg, c.warning], expert: [c.errorBg, c.error] };
  return <Pill label={levelName(level)} bg={m[level][0]} fg={m[level][1]} />;
}
export function MasteryBadge({ mastery }: { mastery: Mastery }) {
  const { c } = useTheme();
  const m: Record<Mastery, [string, string]> = { NEW: [c.subtle, c.subtext], LEARNING: [c.warningBg, c.warning], MASTERED: [c.successBg, c.success] };
  return <Pill label={MASTERY_LABEL[mastery]} bg={m[mastery][0]} fg={m[mastery][1]} />;
}

export function ProgressBar({ value, max = 100 }: { value: number; max?: number }) {
  const { c } = useTheme();
  const pct = max > 0 ? Math.min(100, Math.max(0, (value / max) * 100)) : 0;
  return <View accessibilityRole="progressbar" accessibilityValue={{ min: 0, max: 100, now: Math.round(pct) }} style={{ height: 8, borderRadius: 4, backgroundColor: c.border, overflow: 'hidden' }}>
    <View style={{ width: `${pct}%`, height: '100%', backgroundColor: c.brand, borderRadius: 4 }} /></View>;
}

export function Loading() {
  const { c } = useTheme();
  return <View style={{ paddingVertical: 48, alignItems: 'center' }}><ActivityIndicator color={c.brand} /></View>;
}
export function ErrorBox({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const { c } = useTheme();
  const msg = error instanceof ApiError ? error.message : 'Đã có lỗi xảy ra.';
  return (
    <View accessibilityRole="alert" style={{ backgroundColor: c.errorBg, borderRadius: 12, padding: space.lg, gap: space.sm, alignItems: 'center' }}>
      <T v="sub" tone="error">Đã có lỗi xảy ra</T><T tone="error" style={{ textAlign: 'center' }}>{msg}</T>
      {onRetry && <Button title="Thử lại" onPress={onRetry} small />}
    </View>
  );
}
export function Empty({ title, hint, action }: { title: string; hint?: string; action?: ReactNode }) {
  const { c } = useTheme();
  return (
    <View style={{ borderWidth: 1, borderStyle: 'dashed', borderColor: c.border, borderRadius: 12, padding: space.xl, alignItems: 'center', gap: space.sm }}>
      <T v="sub" style={{ textAlign: 'center' }}>{title}</T>{hint && <T tone="subtext" style={{ textAlign: 'center' }}>{hint}</T>}{action}
    </View>
  );
}

/** loading / error / data cho một react-query. */
export function Async<T>({ q, children, empty }: {
  q: { isLoading: boolean; isError: boolean; error: unknown; data: T | undefined; refetch: () => unknown };
  children: (d: T) => ReactNode; empty?: (d: T) => ReactNode | null;
}) {
  if (q.isLoading) return <Loading />;
  if (q.isError) return <ErrorBox error={q.error} onRetry={() => q.refetch()} />;
  if (q.data === undefined) return null;
  return <>{empty?.(q.data) ?? children(q.data)}</>;
}

export function Skeleton({ height = 14, width = 120 }: { height?: number; width?: number | `${number}%` }) {
  const { c } = useTheme();
  return <View accessibilityElementsHidden importantForAccessibility="no" style={{ height, width, borderRadius: 6, backgroundColor: c.border }} />;
}
