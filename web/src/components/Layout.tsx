import { useEffect, useRef, useState, type ReactNode } from 'react';
import { Link, NavLink, Outlet, useLocation, useMatch, useNavigate } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext';
import { useDashboard } from '../lib/hooks';
import { initials } from '../lib/greeting';
import { isStaff } from '../lib/roles';
import { useTheme } from '../lib/useTheme';
import { CommandPalette } from './CommandPalette';
import { StudyTimeTracker } from './StudyTimeTracker';
import { Button, cx } from './ui';
import { IconCheck, IconHelp, IconHome, IconBook, IconRepeat, IconSettings, IconMoon, IconSun, IconLogOut, IconSearch } from './icons';

// ------------------------------------------------------------------ icon (stroke 2, theo thiết kế Subframe)

const PATH = {
  home: 'm3 9 9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zm6 13V12h6v10',
  articles: 'M2 3h6a4 4 0 0 1 4 4v14a3 3 0 0 0-3-3H2zm20 0h-6a4 4 0 0 0-4 4v14a3 3 0 0 1 3-3h7z',
  questions: 'M2 12a10 10 0 1 0 20 0 10 10 0 1 0-20 0m7.09-3a3 3 0 0 1 5.83 1c0 2-3 3-3 3m.08 4h.01',
  quiz: 'M20 6 9 17l-5-5',
  admin: 'M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10',
  ai: 'M12 3l1.9 5.8L20 10.7l-5.1 3.7 1.9 5.9L12 16.6l-4.8 3.7 1.9-5.9L4 10.7l6.1-1.9z',
  exam: 'M9 11l3 3L22 4M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11',
  review: 'M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8m0-5v5h-5m5 4a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16m5 0H3v5',
  progress: 'M3 3v16a2 2 0 0 0 2 2h16m-3-4V9m-5 8V5M8 17v-3',
  saved: 'm19 21-7-4-7 4V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z',
  settings: 'M20 7h-9m3 10H5m15 0a3 3 0 1 0-6 0 3 3 0 1 0 6 0M10 7a3 3 0 1 0-6 0 3 3 0 1 0 6 0',
  search: 'M3 11a8 8 0 1 0 16 0 8 8 0 1 0-16 0m18 10-4.3-4.3',
  flame: 'M8.5 14.5A2.5 2.5 0 0 0 11 12c0-1.38-.5-2-1-3-1.072-2.143-.224-4.054 2-6 .5 2.5 2 4.9 4 6.5s3 3.5 3 5.5a7 7 0 1 1-14 0c0-1.153.433-2.294 1-3a2.5 2.5 0 0 0 2.5 2.5',
  logo: 'M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2m10 9a3 3 0 1 0-6 0 3 3 0 1 0 6 0',
} as const;

function Svg({ d, size = 16, className }: { d: string; size?: number; className?: string }) {
  return <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth={2}
    strokeLinecap="round" strokeLinejoin="round" aria-hidden className={cx('flex-none', className)}><path d={d} /></svg>;
}

// ---------------------------------------------------------------------- Sidebar (w-60)

function SideItem({ to, icon, label, end, badge }: { to: string; icon: keyof typeof PATH; label: string; end?: boolean; badge?: number }) {
  return (
    <NavLink to={to} end={end}
      className={({ isActive }) => cx('flex h-9 w-full flex-none items-center gap-3 rounded-md px-3',
        isActive ? 'bg-brand-50 hover:bg-brand-100' : 'hover:bg-neutral-100')}>
      {({ isActive }) => (
        <>
          <Svg d={PATH[icon]} className={isActive ? 'text-brand-700' : 'text-subtext-color'} />
          <span className={cx('text-body', badge !== undefined && 'grow shrink-0 basis-0', isActive ? 'text-body-bold text-brand-700' : 'text-default-font')}>{label}</span>
          {badge !== undefined && badge > 0 && (
            <span className="flex h-5 min-w-[20px] items-center justify-center rounded-full bg-brand-100 px-1.5 text-caption-bold text-brand-700">{badge}</span>)}
        </>)}
    </NavLink>
  );
}

function SideSection({ label, children }: { label: string; children: ReactNode }) {
  return <div className="flex w-full flex-col items-start gap-1">
    <span className="px-3 pb-1 text-caption-bold text-tertiary-font">{label}</span>{children}
  </div>;
}

function Sidebar({ signedIn, due, staff }: { signedIn: boolean; due: number; staff: boolean }) {
  return (
    <aside className="fixed inset-y-0 left-0 z-20 hidden w-60 flex-col items-start justify-between border-r border-neutral-border bg-subtle-background px-3 py-4 md:flex">
      <nav aria-label="Điều hướng chính" className="flex w-full flex-col items-start gap-6">
        <Link to="/" className="flex w-full items-center gap-2 px-3 py-1">
          <span className="flex h-8 w-8 flex-none items-center justify-center rounded-lg bg-brand-primary text-on-brand"><Svg d={PATH.logo} /></span>
          <span className="text-subheader text-default-font">InterviewVault</span>
        </Link>
        <SideItem to="/" icon="home" label="Trang chủ" end />
        <SideSection label="Nội dung">
          <SideItem to="/articles" icon="articles" label="Bài viết chuyên sâu" />
          {signedIn && <SideItem to="/questions" icon="questions" label="Bộ câu hỏi phỏng vấn" />}
          <SideItem to="/quiz" icon="quiz" label="Trắc nghiệm" />
        </SideSection>
        {signedIn && (
          <>
            <SideSection label="Học tập">
              <SideItem to="/review" icon="review" label="Ôn tập" badge={due} />
              <SideItem to="/tutor" icon="ai" label="Ôn tập với AI" />
              <SideItem to="/exams" icon="exam" label="Bài thi" />
              <SideItem to="/progress" icon="progress" label="Tiến độ" />
            </SideSection>
            <SideSection label="Cá nhân">
              <SideItem to="/saved" icon="saved" label="Đã lưu và ghi chú" />
            </SideSection>
            {staff && (
              <SideSection label="Quản trị">
                <SideItem to="/admin" icon="admin" label="Quản trị" />
              </SideSection>)}
          </>)}
      </nav>
      <SideItem to="/settings" icon="settings" label="Cài đặt" />
    </aside>
  );
}

// ------------------------------------------------------------------------ Topbar (h-16)

const TITLES: [RegExp, string][] = [
  [/^\/$/, 'Trang chủ'], [/^\/topics\/[^/]+\/quiz$/, 'Trắc nghiệm'], [/^\/topics\//, 'Chủ đề'], [/^\/quiz/, 'Trắc nghiệm'],
  [/^\/articles/, 'Bài viết chuyên sâu'], [/^\/questions/, 'Bộ câu hỏi phỏng vấn'], [/^\/review/, 'Ôn tập'],
  [/^\/mock/, 'Phỏng vấn thử'], [/^\/progress/, 'Tiến độ'], [/^\/exams/, 'Bài thi'], [/^\/tutor/, 'Ôn tập với AI'], [/^\/admin/, 'Quản trị'], [/^\/saved/, 'Đã lưu và ghi chú'], [/^\/settings/, 'Cài đặt'],
  [/^\/onboarding/, 'Thiết lập'], [/^\/login/, 'Đăng nhập'], [/^\/register/, 'Đăng ký'],
];
const titleOf = (path: string) => TITLES.find(([re]) => re.test(path))?.[1] ?? '';

function AccountMenu() {
  const { user, logout } = useAuth();
  const { isDark, setMode } = useTheme();
  const nav = useNavigate();
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => { if (!ref.current?.contains(e.target as Node)) setOpen(false); };
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('mousedown', onDown); document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('mousedown', onDown); document.removeEventListener('keydown', onKey); };
  }, [open]);
  if (!user) return null;
  return (
    <div ref={ref} className="relative">
      <button type="button" aria-haspopup="menu" aria-expanded={open} aria-label="Tài khoản" onClick={() => setOpen((v) => !v)}
        className="flex h-8 w-8 flex-none items-center justify-center rounded-full bg-brand-100 text-caption-bold text-brand-700">{initials(user.displayName)}</button>
      {open && (
        <div role="menu" className="absolute right-0 top-10 z-40 w-64 rounded-lg border border-neutral-border bg-surface-card p-2 shadow-lg">
          <div className="px-3 py-2"><div className="truncate text-body-bold text-default-font">{user.displayName}</div><div className="truncate text-caption text-tertiary-font">{user.email}</div></div>
          <button role="menuitem" onClick={() => setMode(isDark ? 'light' : 'dark')} className="flex h-9 w-full items-center gap-3 rounded-md px-3 text-body text-default-font hover:bg-neutral-100">
            {isDark ? <IconSun size={16} /> : <IconMoon size={16} />}{isDark ? 'Giao diện sáng' : 'Giao diện tối'}
          </button>
          <button role="menuitem" onClick={async () => { setOpen(false); await logout(); nav('/'); }} className="flex h-9 w-full items-center gap-3 rounded-md px-3 text-body text-default-font hover:bg-neutral-100">
            <IconLogOut size={16} />Đăng xuất
          </button>
        </div>)}
    </div>
  );
}

function Topbar({ title, onSearch }: { title: string; onSearch: () => void }) {
  const { user } = useAuth();
  const { isDark, setMode } = useTheme();
  const d = useDashboard();
  const daysLeft = d.data?.interviewDaysLeft;
  return (
    <header className="sticky top-0 z-10 hidden h-16 w-full items-center justify-between gap-6 border-b border-neutral-border bg-default-background px-8 md:flex">
      <span className="whitespace-nowrap text-subheader text-default-font">{title}</span>
      <div className="flex items-center gap-4">
        <button type="button" onClick={onSearch}
          className="flex h-10 w-80 flex-none items-center gap-2 rounded-md border border-neutral-border bg-subtle-background px-3 text-left max-lg:w-56">
          <Svg d={PATH.search} className="text-subtext-color" />
          <span className="grow shrink-0 basis-0 text-body text-tertiary-font">Tìm bài viết, câu hỏi…</span>
          <kbd className="flex h-6 items-center rounded-sm border border-neutral-border bg-default-background px-1.5 text-caption text-subtext-color">⌘K</kbd>
        </button>
        {user && daysLeft !== null && daysLeft !== undefined && (
          <div className="hidden h-8 items-center rounded-full bg-warning-100 px-3 lg:flex">
            <span className="whitespace-nowrap text-caption-bold text-warning-800">{daysLeft === 0 ? 'Phỏng vấn hôm nay' : `Còn ${daysLeft} ngày tới phỏng vấn`}</span>
          </div>)}
        {user && d.data && (
          <div className="flex items-center gap-1.5" title={`Chuỗi ngày học dài nhất: ${d.data.longestStreakDays} ngày`}>
            <Svg d={PATH.flame} size={16} className="text-warning-600" />
            <span className="whitespace-nowrap text-body-bold text-default-font">{d.data.streakDays} ngày</span>
          </div>)}
        {user ? <AccountMenu /> : (
          <>
            <Button variant="ghost" size="sm" aria-label={isDark ? 'Chuyển sang giao diện sáng' : 'Chuyển sang giao diện tối'} onClick={() => setMode(isDark ? 'light' : 'dark')}>{isDark ? <IconSun /> : <IconMoon />}</Button>
            <Link to="/login" className="inline-flex h-10 items-center justify-center rounded-md bg-brand-primary px-4 text-body-bold text-on-brand hover:bg-brand-hover">Đăng nhập</Link>
          </>)}
      </div>
    </header>
  );
}

// ------------------------------------------------------------------- mobile (giữ nguyên)

function Brand() {
  return <Link to="/" className="flex items-center gap-2 text-subheader text-default-font">
    <span className="grid h-8 w-8 place-items-center rounded-lg bg-brand-600 text-white"><Svg d={PATH.logo} /></span>
    InterviewVault
  </Link>;
}

type Tab = { to: string; label: string; icon: typeof IconHome; tab?: string };
const TABS_USER: Tab[] = [
  { to: '/', label: 'Trang chủ', icon: IconHome }, { to: '/articles', label: 'Bài viết', icon: IconBook },
  { to: '/questions', label: 'Câu hỏi', icon: IconHelp }, { to: '/quiz', label: 'Quiz', icon: IconCheck },
  { to: '/review', label: 'Ôn tập', icon: IconRepeat }, { to: '/settings', label: 'Cài đặt', icon: IconSettings },
];
const TABS_GUEST: Tab[] = TABS_USER.filter((t) => ['/', '/articles', '/quiz'].includes(t.to));

export function Layout() {
  const { user } = useAuth();
  const { isDark, setMode } = useTheme();
  const { pathname } = useLocation();
  // Trang đọc bài: cột nội dung 900px + mục lục 220px nên cần khung rộng hơn.
  const reading = useMatch('/articles/:slug');
  const [palette, setPalette] = useState(false);
  const d = useDashboard();
  const tabs = user ? TABS_USER : TABS_GUEST;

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

      <Sidebar signedIn={!!user} due={d.data?.dueCount ?? 0} staff={isStaff(user?.role)} />

      {/* Header mobile */}
      <header className="sticky top-0 z-20 flex h-14 items-center justify-between border-b border-neutral-border bg-default-background/95 px-4 backdrop-blur md:hidden">
        <Brand />
        <div className="flex items-center gap-1">
          {isStaff(user?.role) && <Link to="/admin" aria-label="Quản trị" title="Quản trị" className="grid h-8 w-8 place-items-center rounded-md text-default-font hover:bg-neutral-100"><Svg d={PATH.admin} /></Link>}
          {user && <Link to="/tutor" aria-label="Ôn tập với AI" title="Ôn tập với AI" className="grid h-8 w-8 place-items-center rounded-md text-default-font hover:bg-neutral-100"><Svg d={PATH.ai} /></Link>}
          <Button variant="ghost" size="sm" aria-label="Tìm kiếm" onClick={() => setPalette(true)}><IconSearch /></Button>
          <Button variant="ghost" size="sm" aria-label={isDark ? 'Chuyển sang giao diện sáng' : 'Chuyển sang giao diện tối'} onClick={() => setMode(isDark ? 'light' : 'dark')}>{isDark ? <IconSun /> : <IconMoon />}</Button>
        </div>
      </header>

      <div className="md:ml-60">
        <Topbar title={titleOf(pathname)} onSearch={() => setPalette(true)} />
        <main id="main" className="px-4 pb-28 pt-6 md:px-8 md:py-8">
          <div className={cx('mx-auto', reading ? 'max-w-[1160px]' : 'max-w-[1400px]')}><Outlet /></div>
        </main>
      </div>

      {/* Tab bar mobile */}
      <nav aria-label="Điều hướng" style={{ gridTemplateColumns: `repeat(${tabs.length + (user ? 0 : 1)}, minmax(0, 1fr))` }}
        className="fixed inset-x-0 bottom-0 z-20 grid border-t border-neutral-border bg-default-background pb-[env(safe-area-inset-bottom)] md:hidden">
        {tabs.map(({ to, label, tab, icon: Icon }) => (
          <NavLink key={to} to={to} end={to === '/'}
            className={({ isActive }) => cx('flex flex-col items-center gap-0.5 py-2 text-[11px] leading-4', isActive ? 'text-brand-600' : 'text-tertiary-font')}>
            <Icon size={22} />{tab ?? label}
          </NavLink>
        ))}
        {!user && <NavLink to="/login" className="flex flex-col items-center gap-0.5 py-2 text-[11px] leading-4 text-brand-600"><IconLogOut size={22} />Đăng nhập</NavLink>}
      </nav>

      <StudyTimeTracker />
      <CommandPalette open={palette} onClose={() => setPalette(false)} />
    </div>
  );
}
