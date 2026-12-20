import { useEffect, useRef, useState, type RefObject } from 'react';
import { Link, NavLink, Outlet, useLocation, useMatch, useNavigate } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import { useDashboard } from '../lib/hooks';
import { initials } from '../lib/greeting';
import { P, type GroupCode } from '../lib/permissions';
import { useTheme } from '../lib/useTheme';
import { CommandPalette } from './CommandPalette';
import { StudyTimeTracker } from './StudyTimeTracker';
import { Button, cx } from './ui';
import { IconLogOut, IconMoon, IconSearch, IconSun } from './icons';

/* Thiết kế: Subframe canvas "Web – Menu" (Web/Menu/Đã đăng nhập, Web/Menu/Khách, Mobile/Menu/Thanh dưới, Mobile/Menu/Ngăn Thêm).
   Nhãn menu trùng tiêu đề trang đích. */

// ------------------------------------------------------------------ icon (Lucide, stroke 2)

const PATH = {
  home: 'm3 9 9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zm6 13V12h6v10',
  articles: 'M2 3h6a4 4 0 0 1 4 4v14a3 3 0 0 0-3-3H2zm20 0h-6a4 4 0 0 0-4 4v14a3 3 0 0 1 3-3h7z',
  questions: 'M2 12a10 10 0 1 0 20 0 10 10 0 1 0-20 0m7.09-3a3 3 0 0 1 5.83 1c0 2-3 3-3 3m.08 4h.01',
  quiz: 'm3 17 2 2 4-4M3 7l2 2 4-4m4 1h8m-8 6h8m-8 6h8',
  exam: 'M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2m1-2h6a1 1 0 0 1 1 1v2a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1m0 12 2 2 4-4',
  mock: 'M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3m7 8v2a7 7 0 0 1-14 0v-2m7 9v3',
  ai: 'M9.94 15.5a2 2 0 0 0-1.44-1.44l-6.13-1.58a.5.5 0 0 1 0-.96L8.5 9.94A2 2 0 0 0 9.94 8.5l1.58-6.13a.5.5 0 0 1 .96 0l1.58 6.13a2 2 0 0 0 1.44 1.44l6.13 1.58a.5.5 0 0 1 0 .96l-6.13 1.58a2 2 0 0 0-1.44 1.44l-1.58 6.13a.5.5 0 0 1-.96 0z',
  review: 'M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8m0-5v5h-5m5 4a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16m5 0H3v5',
  progress: 'M3 3v16a2 2 0 0 0 2 2h16m-3-4V9m-5 8V5M8 17v-3',
  saved: 'm19 21-7-4-7 4V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z',
  admin: 'M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10',
  settings: 'M20 7h-9m3 10H5m15 0a3 3 0 1 0-6 0 3 3 0 1 0 6 0M10 7a3 3 0 1 0-6 0 3 3 0 1 0 6 0',
  search: 'M3 11a8 8 0 1 0 16 0 8 8 0 1 0-16 0m18 10-4.3-4.3',
  flame: 'M8.5 14.5A2.5 2.5 0 0 0 11 12c0-1.38-.5-2-1-3-1.072-2.143-.224-4.054 2-6 .5 2.5 2 4.9 4 6.5s3 3.5 3 5.5a7 7 0 1 1-14 0c0-1.153.433-2.294 1-3a2.5 2.5 0 0 0 2.5 2.5',
  logo: 'M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2m10 9a3 3 0 1 0-6 0 3 3 0 1 0 6 0',
  more: 'M4 6h16M4 12h16M4 18h16',
  chevrons: 'm7 15 5 5 5-5M7 9l5-5 5 5',
} as const;
type IconName = keyof typeof PATH;

function Svg({ d, size = 16, className }: { d: string; size?: number; className?: string }) {
  return <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2}
    strokeLinecap="round" strokeLinejoin="round" aria-hidden className={cx('flex-none', className)}><path d={d} /></svg>;
}

// ------------------------------------------------------------------ cấu trúc menu (một nguồn cho desktop + mobile)

/** `group`: nhóm chức năng trong ma trận phân quyền; mục chỉ hiện khi vai trò có ít nhất một quyền trong nhóm. */
type Item = { to: string; icon: IconName; label: string; end?: boolean; badge?: 'due' | 'reports'; group?: GroupCode };
type Group = { label: string; items: Item[] };

const HOME: Item = { to: '/', icon: 'home', label: 'Trang chủ', end: true };
const ARTICLES: Item = { to: '/articles', icon: 'articles', label: 'Bài viết chuyên sâu', group: 'ARTICLES' };
const QUESTIONS: Item = { to: '/questions', icon: 'questions', label: 'Bộ câu hỏi phỏng vấn', group: 'QUESTIONS' };
const QUIZ: Item = { to: '/quiz', icon: 'quiz', label: 'Trắc nghiệm theo chủ đề', group: 'QUIZ' };
const EXAMS: Item = { to: '/exams', icon: 'exam', label: 'Đề thi tổng hợp', group: 'EXAMS' };
const MOCK: Item = { to: '/mock', icon: 'mock', label: 'Phỏng vấn thử', group: 'MOCK' };
const TUTOR: Item = { to: '/tutor', icon: 'ai', label: 'Luyện tự luận với AI', group: 'TUTOR' };
const REVIEW: Item = { to: '/review', icon: 'review', label: 'Ôn thẻ đến hạn', badge: 'due', group: 'REVIEW' };
const PROGRESS: Item = { to: '/progress', icon: 'progress', label: 'Tiến độ', group: 'PROGRESS' };
const SAVED: Item = { to: '/saved', icon: 'saved', label: 'Đã lưu', group: 'SAVED' };
const ADMIN: Item = { to: '/admin', icon: 'admin', label: 'Quản trị hệ thống', badge: 'reports', group: 'ADMIN' };
const SETTINGS: Item = { to: '/settings', icon: 'settings', label: 'Cài đặt' };

const USER_GROUPS: Group[] = [
  { label: 'Học', items: [ARTICLES, QUESTIONS] },
  { label: 'Luyện tập', items: [QUIZ, EXAMS, MOCK, TUTOR] },
  { label: 'Ôn và theo dõi', items: [REVIEW, PROGRESS, SAVED] },
];
const GUEST_GROUPS: Group[] = [{ label: 'Học và luyện tập', items: [ARTICLES, QUIZ] }];

/** Lọc mục menu theo ma trận phân quyền; bỏ nhóm menu không còn mục nào. */
function useMenuFilter() {
  const { canGroup } = useAuth();
  const show = (it: { group?: GroupCode }) => !it.group || canGroup(it.group);
  const groups = (gs: Group[]) => gs.map((g) => ({ ...g, items: g.items.filter(show) })).filter((g) => g.items.length > 0);
  return { show, groups };
}

/** Tiêu đề thanh trên = nhãn menu của trang đang mở. */
const TITLES: [RegExp, string][] = [
  [/^\/$/, HOME.label], [/^\/topics\/[^/]+\/quiz$/, QUIZ.label], [/^\/topics\//, 'Chủ đề'], [/^\/quiz/, QUIZ.label],
  [/^\/articles/, ARTICLES.label], [/^\/questions/, QUESTIONS.label], [/^\/review/, REVIEW.label], [/^\/mock/, MOCK.label],
  [/^\/progress/, PROGRESS.label], [/^\/exams/, EXAMS.label], [/^\/tutor/, TUTOR.label], [/^\/admin/, ADMIN.label],
  [/^\/saved/, SAVED.label], [/^\/settings/, SETTINGS.label], [/^\/onboarding/, 'Thiết lập'], [/^\/login/, 'Đăng nhập'], [/^\/register/, 'Đăng ký'],
];
const titleOf = (path: string) => TITLES.find(([re]) => re.test(path))?.[1] ?? '';

/** Số hiện cạnh mục: thẻ đến hạn và báo cáo câu hỏi AI chờ xử lý (theo quyền của vai trò). */
function useBadges(): Record<NonNullable<Item['badge']>, number> {
  const { user, can } = useAuth();
  const d = useDashboard();
  const stats = useQuery({ queryKey: ['admin-stats'], queryFn: api.adminStats, enabled: !!user && can(P.ADMIN_OVERVIEW), staleTime: 60_000 });
  return { due: d.data?.dueCount ?? 0, reports: can(P.ADMIN_REPORTS_RESOLVE) ? stats.data?.openReports ?? 0 : 0 };
}

function Badge({ kind, n, small }: { kind: 'due' | 'reports'; n: number; small?: boolean }) {
  if (n <= 0) return null;
  return (
    <span className={cx('flex flex-none items-center justify-center rounded-full font-semibold',
      small ? 'h-4 min-w-[16px] px-1 text-[10px] leading-3' : 'h-5 min-w-[20px] px-1.5 text-caption-bold',
      kind === 'due' ? 'bg-brand-600 text-white' : 'bg-warning-100 text-warning-800')}
      aria-label={kind === 'due' ? `${n} thẻ đến hạn` : `${n} báo cáo chờ xử lý`}>{n > 99 ? '99+' : n}</span>
  );
}

// ---------------------------------------------------------------------- Sidebar (w-64)

function SideItem({ item, count }: { item: Item; count?: number }) {
  return (
    <NavLink to={item.to} end={item.end}
      className={({ isActive }) => cx('flex h-9 w-full flex-none items-center gap-3 rounded-md px-3',
        isActive ? 'bg-brand-50 hover:bg-brand-100' : 'hover:bg-neutral-100')}>
      {({ isActive }) => (
        <>
          <Svg d={PATH[item.icon]} className={isActive ? 'text-brand-700' : 'text-subtext-color'} />
          <span className={cx('min-w-0 flex-1 truncate', isActive ? 'text-body-bold text-brand-700' : 'text-body text-default-font')}>{item.label}</span>
          {item.badge && count !== undefined && <Badge kind={item.badge} n={count} />}
        </>)}
    </NavLink>
  );
}

function SideGroup({ group, badges, divided }: { group: Group; badges: Record<string, number>; divided?: boolean }) {
  return (
    <div className={cx('flex w-full flex-col items-start gap-0.5', divided && 'border-t border-neutral-border pt-4')}>
      <span className="px-3 pb-1 text-caption-bold text-tertiary-font">{group.label}</span>
      {group.items.map((it) => <SideItem key={it.to} item={it} count={it.badge ? badges[it.badge] : undefined} />)}
    </div>
  );
}

/** Đóng khi bấm ra ngoài hoặc nhấn Esc. */
function useDismiss(open: boolean, close: () => void, ref: RefObject<HTMLElement | null>) {
  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => { if (!ref.current?.contains(e.target as Node)) close(); };
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') close(); };
    document.addEventListener('mousedown', onDown); document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('mousedown', onDown); document.removeEventListener('keydown', onKey); };
  }, [open, close, ref]);
}

/** Thẻ tài khoản cuối sidebar: bấm mở menu đổi giao diện / đăng xuất (mở lên trên). */
function AccountButton() {
  const { user, logout, roleName } = useAuth();
  const { isDark, setMode } = useTheme();
  const nav = useNavigate();
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  useDismiss(open, () => setOpen(false), ref);
  if (!user) return null;
  return (
    <div ref={ref} className="relative w-full">
      <button type="button" aria-haspopup="menu" aria-expanded={open} onClick={() => setOpen((v) => !v)}
        className="flex w-full items-center gap-3 rounded-md px-3 py-2 text-left hover:bg-neutral-100">
        <span className="flex h-8 w-8 flex-none items-center justify-center rounded-full bg-brand-100 text-caption-bold text-brand-700">{initials(user.displayName)}</span>
        <span className="flex min-w-0 flex-1 flex-col">
          <span className="truncate text-body-bold text-default-font">{user.displayName}</span>
          <span className="truncate text-caption text-tertiary-font">{roleName}</span>
        </span>
        <Svg d={PATH.chevrons} size={14} className="text-subtext-color" />
      </button>
      {open && (
        <div role="menu" className="absolute bottom-full left-0 right-0 z-40 mb-2 rounded-lg border border-neutral-border bg-surface-card p-2 shadow-lg">
          <div className="px-3 py-2"><div className="truncate text-caption text-tertiary-font">{user.email}</div></div>
          <button role="menuitem" onClick={() => { setMode(isDark ? 'light' : 'dark'); setOpen(false); }}
            className="flex h-9 w-full items-center gap-3 rounded-md px-3 text-body text-default-font hover:bg-neutral-100">
            {isDark ? <IconSun size={16} /> : <IconMoon size={16} />}{isDark ? 'Giao diện sáng' : 'Giao diện tối'}
          </button>
          <button role="menuitem" onClick={async () => { setOpen(false); await logout(); nav('/'); }}
            className="flex h-9 w-full items-center gap-3 rounded-md px-3 text-body text-default-font hover:bg-neutral-100">
            <IconLogOut size={16} />Đăng xuất
          </button>
        </div>)}
    </div>
  );
}

function GuestInvite() {
  return (
    <div className="flex w-full flex-col gap-3 rounded-lg border border-neutral-border bg-default-background p-3">
      <div className="flex flex-col gap-1">
        <span className="text-body-bold text-default-font">Đăng nhập để mở thêm</span>
        <span className="text-caption text-subtext-color">Tài khoản miễn phí, lưu tiến độ trên mọi thiết bị.</span>
      </div>
      <ul className="flex flex-col gap-1.5 text-caption text-subtext-color">
        <li>• {QUESTIONS.label}</li>
        <li>• {EXAMS.label} và {MOCK.label.toLowerCase()}</li>
        <li>• {TUTOR.label}</li>
        <li>• {REVIEW.label}, tiến độ, mục đã lưu</li>
      </ul>
      <Link to="/register" className="inline-flex h-8 items-center justify-center rounded-md bg-brand-primary px-3 text-body-bold text-on-brand hover:bg-brand-hover">Tạo tài khoản</Link>
      <span className="text-center text-caption text-subtext-color">Đã có tài khoản? Đăng nhập ở góc trên.</span>
    </div>
  );
}

function Sidebar() {
  const { user } = useAuth();
  const badges = useBadges();
  const menu = useMenuFilter();
  return (
    <aside className="fixed inset-y-0 left-0 z-20 hidden w-64 flex-col justify-between border-r border-neutral-border bg-subtle-background px-3 py-4 md:flex">
      <nav aria-label="Điều hướng chính" className="flex min-h-0 w-full flex-col items-start gap-5 overflow-y-auto">
        <Link to="/" className="flex w-full items-center gap-2.5 px-3 py-1">
          <span className="flex h-8 w-8 flex-none items-center justify-center rounded-lg bg-brand-primary text-on-brand"><Svg d={PATH.logo} /></span>
          <span className="flex flex-col">
            <span className="text-subheader text-default-font">InterviewVault</span>
            <span className="text-caption text-tertiary-font">Ôn phỏng vấn Java Backend</span>
          </span>
        </Link>
        <SideItem item={HOME} />
        {menu.groups(user ? USER_GROUPS : GUEST_GROUPS).map((g) => <SideGroup key={g.label} group={g} badges={badges} />)}
        {user && menu.show(ADMIN) && <SideGroup group={{ label: 'Quản trị', items: [ADMIN] }} badges={badges} divided />}
        {!user && <GuestInvite />}
      </nav>
      <div className="flex w-full flex-col gap-1 border-t border-neutral-border pt-3">
        <SideItem item={SETTINGS} />
        <AccountButton />
      </div>
    </aside>
  );
}

// ------------------------------------------------------------------------ Topbar (h-16)

function Topbar({ title, onSearch }: { title: string; onSearch: () => void }) {
  const { user } = useAuth();
  const { isDark, setMode } = useTheme();
  const d = useDashboard();
  const daysLeft = d.data?.interviewDaysLeft;
  return (
    <header className="sticky top-0 z-10 hidden h-16 w-full items-center justify-between gap-6 border-b border-neutral-border bg-default-background px-8 md:flex">
      <span className="truncate text-subheader text-default-font">{title}</span>
      <div className="flex items-center gap-4">
        <button type="button" onClick={onSearch}
          className="flex h-10 w-80 flex-none cursor-pointer items-center gap-2 rounded-md border border-neutral-border bg-subtle-background px-3 text-left transition-colors hover:border-neutral-300 hover:bg-neutral-100 max-lg:w-56">
          <Svg d={PATH.search} className="text-subtext-color" />
          <span className="min-w-0 flex-1 truncate text-body text-tertiary-font">Tìm bài viết, câu hỏi…</span>
          <kbd className="flex h-6 shrink-0 items-center rounded-sm border border-neutral-border bg-default-background px-1.5 text-caption text-subtext-color">⌘K</kbd>
        </button>
        {user && daysLeft !== null && daysLeft !== undefined && (
          <span className="hidden h-8 items-center whitespace-nowrap rounded-full bg-warning-100 px-3 text-caption-bold text-warning-800 lg:flex">
            {daysLeft === 0 ? 'Phỏng vấn hôm nay' : `Còn ${daysLeft} ngày tới phỏng vấn`}
          </span>)}
        {user && d.data && (
          <span className="flex items-center gap-1.5 whitespace-nowrap" title={`Chuỗi ngày học dài nhất: ${d.data.longestStreakDays} ngày`}>
            <Svg d={PATH.flame} className="text-warning-600" />
            <span className="text-body-bold text-default-font">{d.data.streakDays} ngày liên tiếp</span>
          </span>)}
        {!user && (
          <>
            <Button variant="ghost" onClick={() => setMode(isDark ? 'light' : 'dark')}>
              {isDark ? <IconSun size={16} /> : <IconMoon size={16} />}{isDark ? 'Giao diện sáng' : 'Giao diện tối'}
            </Button>
            <Link to="/login" className="inline-flex h-10 items-center justify-center rounded-md border border-neutral-border bg-default-background px-4 text-body-bold text-default-font hover:bg-neutral-100">Đăng nhập</Link>
          </>)}
      </div>
    </header>
  );
}

// ------------------------------------------------------------------- mobile

type Tab = { to: string; icon: IconName; label: string; end?: boolean; badge?: 'due'; group?: GroupCode };
const TABS_USER: Tab[] = [
  { to: '/', icon: 'home', label: 'Trang chủ', end: true }, { to: '/articles', icon: 'articles', label: 'Bài viết', group: 'ARTICLES' },
  { to: '/questions', icon: 'questions', label: 'Câu hỏi', group: 'QUESTIONS' }, { to: '/review', icon: 'review', label: 'Ôn thẻ', badge: 'due', group: 'REVIEW' },
];
const TABS_GUEST: Tab[] = [
  { to: '/', icon: 'home', label: 'Trang chủ', end: true }, { to: '/articles', icon: 'articles', label: 'Bài viết', group: 'ARTICLES' },
  { to: '/quiz', icon: 'quiz', label: 'Trắc nghiệm', group: 'QUIZ' },
];
const tabCls = (active: boolean) => cx('relative flex flex-1 flex-col items-center gap-1 py-1.5 text-caption',
  active ? 'font-semibold text-brand-700' : 'text-subtext-color');

/** Ngăn "Thêm": các mục không nằm trên thanh dưới + tài khoản. */
function MoreSheet({ onClose }: { onClose: () => void }) {
  const { user, logout, roleName } = useAuth();
  const { isDark, setMode } = useTheme();
  const d = useDashboard();
  const badges = useBadges();
  const menu = useMenuFilter();
  const nav = useNavigate();
  const panel = useRef<HTMLDivElement>(null);
  useEffect(() => {
    panel.current?.focus();
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    document.addEventListener('keydown', onKey);
    const prev = document.body.style.overflow; document.body.style.overflow = 'hidden';
    return () => { document.removeEventListener('keydown', onKey); document.body.style.overflow = prev; };
  }, [onClose]);
  if (!user) return null;
  const rest: Item[] = [PROGRESS, SAVED, ADMIN, SETTINGS].filter(menu.show);
  const practice = [QUIZ, EXAMS, MOCK, TUTOR].filter(menu.show);
  return (
    <div className="fixed inset-0 z-40 flex flex-col justify-end bg-black/40 md:hidden" onClick={onClose}>
      <div ref={panel} role="dialog" aria-modal="true" aria-label="Thêm" tabIndex={-1} onClick={(e) => e.stopPropagation()}
        className="flex max-h-[85vh] flex-col gap-4 overflow-y-auto rounded-t-xl bg-default-background px-4 pb-[calc(1.5rem+env(safe-area-inset-bottom))] pt-2 shadow-overlay outline-none">
        <div className="flex justify-center py-1"><span className="h-1 w-10 rounded-full bg-neutral-300" /></div>
        <div className="flex items-center gap-3 rounded-lg bg-subtle-background p-3">
          <span className="flex h-10 w-10 flex-none items-center justify-center rounded-full bg-brand-100 text-body-bold text-brand-700">{initials(user.displayName)}</span>
          <span className="flex min-w-0 flex-1 flex-col">
            <span className="truncate text-body-bold text-default-font">{user.displayName}</span>
            <span className="truncate text-caption text-tertiary-font">
              {roleName}{d.data ? ` · ${d.data.streakDays} ngày liên tiếp` : ''}
            </span>
          </span>
          <Button size="sm" variant="ghost" onClick={onClose}>Đóng</Button>
        </div>
        {practice.length > 0 && <section className="flex flex-col gap-2" aria-label="Luyện tập">
          <span className="text-caption-bold text-tertiary-font">Luyện tập</span>
          <div className="grid grid-cols-2 gap-2">
            {practice.map((it) => (
              <NavLink key={it.to} to={it.to} onClick={onClose}
                className={({ isActive }) => cx('flex flex-col items-start gap-2 rounded-lg border p-3',
                  isActive ? 'border-brand-200 bg-brand-50' : 'border-neutral-border')}>
                <Svg d={PATH[it.icon]} size={20} className="text-brand-700" />
                <span className="text-body-bold text-default-font">{it.label}</span>
              </NavLink>
            ))}
          </div>
        </section>}
        <section className="flex flex-col gap-1" aria-label="Theo dõi và tài khoản">
          <span className="pb-1 text-caption-bold text-tertiary-font">Theo dõi và tài khoản</span>
          {rest.map((it) => (
            <NavLink key={it.to} to={it.to} onClick={onClose}
              className={({ isActive }) => cx('flex h-11 items-center gap-3 rounded-md px-2', isActive ? 'bg-brand-50 text-brand-700' : 'text-default-font')}>
              <Svg d={PATH[it.icon]} size={20} className="text-subtext-color" />
              <span className="flex-1 text-body">{it.label}</span>
              {it.badge && <Badge kind={it.badge} n={badges[it.badge]} />}
            </NavLink>
          ))}
        </section>
        <div className="flex gap-2 border-t border-neutral-border pt-3">
          <Button className="flex-1" onClick={() => setMode(isDark ? 'light' : 'dark')}>
            {isDark ? <IconSun size={16} /> : <IconMoon size={16} />}{isDark ? 'Giao diện sáng' : 'Giao diện tối'}
          </Button>
          <Button className="flex-1" variant="ghost" onClick={async () => { onClose(); await logout(); nav('/'); }}>
            <IconLogOut size={16} />Đăng xuất
          </Button>
        </div>
      </div>
    </div>
  );
}

/** Đường dẫn thuộc ngăn "Thêm" → tô sáng tab Thêm. */
const IN_MORE = /^\/(quiz|topics|exams|mock|tutor|progress|saved|admin|settings)(\/|$)/;

function MobileHeader({ title, onSearch, onAccount }: { title: string; onSearch: () => void; onAccount: () => void }) {
  const { user } = useAuth();
  const { isDark, setMode } = useTheme();
  return (
    <header className="sticky top-0 z-20 flex h-14 items-center justify-between gap-3 border-b border-neutral-border bg-default-background/95 px-4 backdrop-blur md:hidden">
      <Link to="/" className="flex min-w-0 items-center gap-2" aria-label="InterviewVault, về trang chủ">
        <span className="grid h-8 w-8 flex-none place-items-center rounded-lg bg-brand-primary text-on-brand"><Svg d={PATH.logo} /></span>
        <span className="truncate text-subheader text-default-font">{title || 'InterviewVault'}</span>
      </Link>
      <div className="flex flex-none items-center gap-1">
        <Button variant="ghost" size="sm" aria-label="Tìm kiếm" onClick={onSearch}><IconSearch /></Button>
        {user ? (
          <button type="button" aria-label="Tài khoản và menu" onClick={onAccount}
            className="flex h-8 w-8 items-center justify-center rounded-full bg-brand-100 text-caption-bold text-brand-700">{initials(user.displayName)}</button>
        ) : (
          <Button variant="ghost" size="sm" aria-label={isDark ? 'Chuyển sang giao diện sáng' : 'Chuyển sang giao diện tối'} onClick={() => setMode(isDark ? 'light' : 'dark')}>{isDark ? <IconSun /> : <IconMoon />}</Button>
        )}
      </div>
    </header>
  );
}

function TabBar({ onMore, moreOpen }: { onMore: () => void; moreOpen: boolean }) {
  const { user } = useAuth();
  const { pathname } = useLocation();
  const badges = useBadges();
  const { show } = useMenuFilter();
  const tabs = (user ? TABS_USER : TABS_GUEST).filter(show);
  return (
    <nav aria-label="Điều hướng" className="fixed inset-x-0 bottom-0 z-30 flex border-t border-neutral-border bg-default-background pb-[env(safe-area-inset-bottom)] pt-1 md:hidden">
      {tabs.map((t) => (
        <NavLink key={t.to} to={t.to} end={t.end} className={({ isActive }) => tabCls(isActive && !moreOpen)}>
          {({ isActive }) => (
            <>
              <Svg d={PATH[t.icon]} size={22} className={isActive && !moreOpen ? 'text-brand-600' : 'text-subtext-color'} />
              {t.label}
              {t.badge && <span className="absolute left-[calc(50%+4px)] top-0"><Badge kind={t.badge} n={badges[t.badge]} small /></span>}
            </>)}
        </NavLink>
      ))}
      {user ? (
        <button type="button" onClick={onMore} aria-expanded={moreOpen} aria-haspopup="dialog" className={tabCls(moreOpen || IN_MORE.test(pathname))}>
          <Svg d={PATH.more} size={22} className={moreOpen || IN_MORE.test(pathname) ? 'text-brand-600' : 'text-subtext-color'} />Thêm
        </button>
      ) : (
        <NavLink to="/login" className={({ isActive }) => tabCls(isActive)}>
          <IconLogOut size={22} />Đăng nhập
        </NavLink>
      )}
    </nav>
  );
}

// ------------------------------------------------------------------- khung trang

export function Layout() {
  const { pathname } = useLocation();
  // Trang đọc bài: cột nội dung 900px + mục lục 220px nên cần khung rộng hơn.
  const reading = useMatch('/articles/:slug');
  const [palette, setPalette] = useState(false);
  const [more, setMore] = useState(false);
  const title = titleOf(pathname);

  useEffect(() => { setMore(false); }, [pathname]);
  useEffect(() => {
    const on = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') { e.preventDefault(); setPalette((v) => !v); }
    };
    window.addEventListener('keydown', on);
    return () => window.removeEventListener('keydown', on);
  }, []);

  return (
    <div className="min-h-screen bg-default-background">
      <a href="#main" className="sr-only focus:not-sr-only focus:fixed focus:left-2 focus:top-2 focus:z-50 focus:rounded-md focus:bg-brand-600 focus:px-3 focus:py-2 focus:text-white">Bỏ qua điều hướng</a>

      <Sidebar />
      <MobileHeader title={title} onSearch={() => setPalette(true)} onAccount={() => setMore(true)} />

      <div className="md:ml-64">
        <Topbar title={title} onSearch={() => setPalette(true)} />
        <main id="main" className="px-4 pb-28 pt-6 md:px-8 md:py-8">
          <div className={cx('mx-auto', reading ? 'max-w-[1160px]' : 'max-w-[1400px]')}><Outlet /></div>
        </main>
      </div>

      <TabBar onMore={() => setMore((v) => !v)} moreOpen={more} />
      {more && <MoreSheet onClose={() => setMore(false)} />}

      <StudyTimeTracker />
      <CommandPalette open={palette} onClose={() => setPalette(false)} />
    </div>
  );
}

