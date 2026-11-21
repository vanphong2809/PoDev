import { useState, type ReactNode } from 'react';
import { Link, NavLink, useParams } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, api } from '../api/client';
import type { AdminReportRow, AdminUserRow, LevelSlug, Page } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { FilterChip } from '../components/FilterChips';
import { MarkdownInline } from '../components/Markdown';
import { Async, Button, LevelBadge, PageHeader, cx } from '../components/ui';
import { LEVELS, topicName } from '../lib/labels';
import { ROLE_LABEL, isSuperAdmin, roleLabel, type RoleName } from '../lib/roles';
import NotFound from './NotFound';

/* Thiết kế: Subframe canvas "Web – Quản trị" (Web/Admin/Tổng quan, Người dùng, Báo cáo câu hỏi AI, Cài đặt AI, Nhật ký). */

const fmt = (s: string | null) => (s ? new Date(s).toLocaleString('vi-VN', { dateStyle: 'short', timeStyle: 'short' }) : '—');
const pad = (n: number) => String(n).padStart(2, '0');
/** dd/MM HH:mm — gọn cho bảng. */
const fmtShort = (s: string | null) => {
  if (!s) return '—';
  const d = new Date(s);
  return `${pad(d.getDate())}/${pad(d.getMonth() + 1)} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
};
const errMsg = (e: unknown) => (e instanceof ApiError ? e.message : 'Có lỗi xảy ra, vui lòng thử lại.');
const num = (n: number) => n.toLocaleString('vi-VN');

const CARD = 'rounded-xl border border-neutral-border bg-surface-card';
const INPUT = 'h-10 rounded-md border border-strong-border bg-default-background px-3 text-body text-default-font placeholder:text-tertiary-font focus:border-brand-600 focus:outline focus:outline-2 focus:outline-brand-200 disabled:opacity-60';

function Pill({ tone, children }: { tone: 'success' | 'error' | 'warning' | 'info' | 'neutral'; children: ReactNode }) {
  const cls = {
    success: 'bg-success-100 text-success-800', error: 'bg-error-100 text-error-800', warning: 'bg-warning-100 text-warning-800',
    info: 'bg-info-100 text-info-800', neutral: 'bg-neutral-100 text-neutral-700',
  }[tone];
  return <span className={cx('inline-flex whitespace-nowrap rounded-md px-2 py-0.5 text-caption-bold', cls)}>{children}</span>;
}

const ROLE_TONE: Record<string, 'error' | 'warning' | 'neutral'> = { SUPER_ADMIN: 'error', ADMIN: 'warning', DEVELOPER: 'neutral' };
const RoleBadge = ({ role }: { role: string }) => <Pill tone={ROLE_TONE[role] ?? 'neutral'}>{roleLabel(role)}</Pill>;

function ErrorLine({ error }: { error: unknown }) {
  return <p role="alert" className="text-body text-error-800">{errMsg(error)}</p>;
}

/** Dòng tóm tắt + nút trang trước/sau ở cuối danh sách. */
function Pager<T>({ d, unit, onPage }: { d: Page<T>; unit: string; onPage: (p: number) => void }) {
  const from = d.totalItems === 0 ? 0 : d.page * d.size + 1;
  const to = d.page * d.size + d.items.length;
  return (
    <div className="flex w-full flex-wrap items-center justify-between gap-3">
      <span className="text-body text-subtext-color">Hiển thị {from}–{to} trong {num(d.totalItems)} {unit}</span>
      {d.totalPages > 1 && (
        <nav className="flex items-center gap-2" aria-label="Phân trang">
          <Button size="sm" disabled={d.page <= 0} onClick={() => onPage(d.page - 1)}>Trang trước</Button>
          <span className="text-body text-default-font">Trang {d.page + 1} / {d.totalPages}</span>
          <Button size="sm" disabled={d.page >= d.totalPages - 1} onClick={() => onPage(d.page + 1)}>Trang sau</Button>
        </nav>
      )}
    </div>
  );
}

const useStats = () => useQuery({ queryKey: ['admin-stats'], queryFn: api.adminStats });

// ---------------------------------------------------------------- Khung trang

/** Khu Quản trị cho Super Admin và Admin (route đã được chặn với vai trò khác, backend kiểm tra lại mọi thao tác). */
export default function Admin() {
  const { tab = 'overview' } = useParams();
  const { user } = useAuth();
  const stats = useStats();
  const open = stats.data?.openReports ?? 0;
  const tabs = [
    { to: '/admin', label: 'Tổng quan', end: true },
    { to: '/admin/users', label: 'Người dùng' },
    { to: '/admin/reports', label: open > 0 ? `Báo cáo câu hỏi AI (${open})` : 'Báo cáo câu hỏi AI' },
    { to: '/admin/settings', label: 'Cài đặt AI' },
    { to: '/admin/audit', label: 'Nhật ký' },
  ];
  const body: Record<string, ReactNode> = {
    overview: <Overview />, users: <Users />, reports: <Reports />, settings: <AiSettings />, audit: <Audit />,
  };
  if (!(tab in body)) return <NotFound what="trang quản trị" />;
  return (
    <div className="flex w-full flex-col gap-6">
      <div className="flex w-full flex-col gap-4">
        <PageHeader className="mb-0" title="Quản trị hệ thống" subtitle="Theo dõi hệ thống, quản lý tài khoản và cấu hình tính năng AI."
          actions={
            <div className="flex items-center gap-2 rounded-md border border-neutral-border bg-subtle-background px-3 py-1.5">
              <span className="text-caption text-subtext-color">Vai trò của bạn</span>
              <RoleBadge role={user?.role ?? ''} />
            </div>
          } />
        <nav aria-label="Mục quản trị" className="flex w-full overflow-x-auto border-b border-neutral-border">
          {tabs.map((t) => (
            <NavLink key={t.to} to={t.to} end={t.end}
              className={({ isActive }) => cx('-mb-px flex h-11 flex-none items-center whitespace-nowrap border-b-2 px-4 text-body',
                isActive ? 'border-brand-600 text-body-bold text-brand-700' : 'border-transparent text-subtext-color hover:text-default-font')}>
              {t.label}
            </NavLink>
          ))}
        </nav>
      </div>
      {body[tab]}
    </div>
  );
}

// ---------------------------------------------------------------- Tổng quan

function Stat({ label, value, hint, tone, children }: {
  label: string; value: number | string; hint?: ReactNode; tone?: 'error' | 'warning'; children?: ReactNode;
}) {
  const box = tone === 'error' ? 'border-error-100 bg-error-50' : tone === 'warning' ? 'border-warning-100 bg-warning-50' : 'border-neutral-border bg-surface-card';
  const text = tone === 'error' ? 'text-error-800' : tone === 'warning' ? 'text-warning-800' : '';
  return (
    <div className={cx('flex flex-col items-start gap-1 rounded-xl border px-5 py-4', box)}>
      <span className={cx('text-caption', text || 'text-subtext-color')}>{label}</span>
      <span className={cx('text-heading-1', text || 'text-default-font')}>{value}</span>
      {hint && <span className={cx('text-caption', text || 'text-tertiary-font')}>{hint}</span>}
      {children}
    </div>
  );
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="flex w-full flex-col gap-3">
      <h2 className="text-subheader text-default-font">{title}</h2>
      {children}
    </section>
  );
}

const GRID4 = 'grid w-full grid-cols-4 gap-4 mobile:grid-cols-2 mobile:gap-3';

function Overview() {
  const qc = useQueryClient();
  const stats = useStats();
  const content = useQuery({ queryKey: ['admin-content'], queryFn: api.adminContent });
  const ai = useQuery({ queryKey: ['admin-ai-settings'], queryFn: api.adminAiSettings });
  const reload = useMutation({
    mutationFn: api.adminReloadContent,
    onSuccess: (d) => { qc.setQueryData(['admin-content'], d); qc.invalidateQueries({ queryKey: ['admin-audit'] }); },
  });
  const ws = new Date(Date.now() - 6 * 86_400_000);
  const weekStart = `${pad(ws.getDate())}/${pad(ws.getMonth() + 1)}`;

  return (
    <div className="flex flex-col gap-6">
      <Async q={stats} rows={2}>
        {(s) => (
          <>
            <Section title="Người dùng">
              <div className={GRID4}>
                <Stat label="Tổng tài khoản" value={num(Object.values(s.usersByRole).reduce((a, b) => a + b, 0))}
                  hint={`${s.usersByRole.SUPER_ADMIN ?? 0} Super Admin · ${s.usersByRole.ADMIN ?? 0} Admin · ${s.usersByRole.DEVELOPER ?? 0} Developer`} />
                <Stat label="Đăng nhập hôm nay" value={num(s.activeToday)} hint={`${num(s.active7d)} người trong 7 ngày`} />
                <Stat label="Đăng ký mới (7 ngày)" value={num(s.newUsers7d)} hint={`Từ ${weekStart} đến hôm nay`} />
                <Stat label="Tài khoản đang bị khoá" value={num(s.lockedUsers)} tone={s.lockedUsers > 0 ? 'error' : undefined}
                  hint={s.lockedUsers > 0 ? <Link to="/admin/users" className="underline">Xem trong tab Người dùng</Link> : 'Không có tài khoản nào bị khoá'} />
              </div>
            </Section>
            <Section title="Hoạt động học và AI">
              <div className={GRID4}>
                <Stat label="Lượt AI hôm nay" value={num(s.aiCallsToday)}
                  hint={`${num(s.aiCalls7d)} lượt trong 7 ngày · ${num(s.aiTokensToday)} token`} />
                <Stat label="Buổi ôn với AI hôm nay" value={num(s.tutorSessionsToday)}
                  hint={ai.data ? (ai.data.enabled ? 'Luyện tự luận với AI đang bật' : 'Luyện tự luận với AI đang tạm tắt') : undefined} />
                <Stat label="Bài thi đã nộp (7 ngày)" value={num(s.examsSubmitted7d)}
                  hint={content.data ? `Trên ${num(content.data.exams)} đề hiện có` : undefined} />
                <Stat label="Báo cáo câu hỏi AI chờ xử lý" value={num(s.openReports)} tone={s.openReports > 0 ? 'warning' : undefined}
                  hint={s.openReports > 0 ? undefined : 'Không có báo cáo mới'}>
                  {s.openReports > 0 && <Link to="/admin/reports" className="mt-1 inline-flex h-8 items-center rounded-md border border-neutral-border bg-default-background px-3 text-body-bold text-default-font hover:bg-neutral-100">Xem báo cáo</Link>}
                </Stat>
              </div>
            </Section>
          </>
        )}
      </Async>

      <div className="flex w-full items-stretch gap-4 mobile:flex-col">
        <section className={cx(CARD, 'flex min-w-0 flex-1 flex-col gap-4 px-6 py-5 mobile:px-4')} aria-labelledby="adm-content">
          <div className="flex w-full flex-wrap items-center justify-between gap-3">
            <div className="flex flex-col gap-0.5">
              <h2 id="adm-content" className="text-subheader text-default-font">Nội dung</h2>
              <span className="text-caption text-subtext-color">Soạn trong thư mục content/, nạp lại không cần khởi động lại.</span>
            </div>
            <Button loading={reload.isPending} onClick={() => reload.mutate()}>Nạp lại nội dung</Button>
          </div>
          <Async q={content} rows={1}>
            {(c) => (
              <>
                <div className={cx(GRID4, 'gap-3')}>
                  {[
                    [num(c.articles), 'Bài viết'], [num(c.questions), 'Câu hỏi phỏng vấn'],
                    [num(c.quizQuestions), 'Câu trắc nghiệm'], [num(c.exams), `Bài thi (${num(c.examQuestions)} câu)`],
                  ].map(([v, l]) => (
                    <div key={l} className="flex flex-col gap-0.5 rounded-lg bg-subtle-background px-4 py-3">
                      <span className="text-section-header text-default-font">{v}</span>
                      <span className="text-caption text-subtext-color">{l}</span>
                    </div>
                  ))}
                </div>
                <div className="flex w-full flex-wrap items-center gap-2 border-t border-neutral-border pt-3">
                  {c.lastImportOk === null ? <Pill tone="neutral">Chưa nạp</Pill>
                    : c.lastImportOk ? <Pill tone="success">Thành công</Pill> : <Pill tone="error">Lỗi</Pill>}
                  <span className={cx('text-caption', c.lastImportOk === false ? 'text-error-800' : 'text-subtext-color')}>
                    Lần nạp gần nhất {fmt(c.lastImportAt)}
                    {c.lastImportTrigger ? ` · ${c.lastImportTrigger}` : ''}
                    {c.lastImportOk === false && c.lastImportError ? ` · ${c.lastImportError}` : ''}
                    {c.lastImportOk && c.lastImportSummary ? ` · ${c.lastImportSummary}` : ''}
                  </span>
                </div>
              </>
            )}
          </Async>
          {reload.isError && <ErrorLine error={reload.error} />}
        </section>

        <section className={cx(CARD, 'flex w-96 flex-none flex-col gap-4 px-6 py-5 mobile:w-full mobile:px-4')} aria-labelledby="adm-ai">
          <div className="flex w-full items-center justify-between gap-4">
            <h2 id="adm-ai" className="text-subheader text-default-font">Luyện tự luận với AI</h2>
            {ai.data && (ai.data.enabled ? <Pill tone="success">Đang bật</Pill> : <Pill tone="neutral">Đang tắt</Pill>)}
          </div>
          <Async q={ai} rows={1}>
            {(a) => (
              <dl className="flex w-full flex-col gap-2 text-body">
                <KV k="Model"><span className="font-mono text-default-font">{a.primaryModel}</span></KV>
                <KV k="Nhà cung cấp"><span className="text-body-bold text-default-font">{providerLabel(a.providers[0])}</span></KV>
                <KV k="Hạn mức mỗi người"><span className="text-body-bold text-default-font">{num(a.dailyLimit)} lượt / ngày</span></KV>
              </dl>
            )}
          </Async>
          <div className="mt-auto flex w-full justify-end border-t border-neutral-border pt-3">
            <Link to="/admin/settings" className="inline-flex h-8 items-center rounded-md px-3 text-body-bold text-default-font hover:bg-neutral-100">Mở Cài đặt AI</Link>
          </div>
        </section>
      </div>
    </div>
  );
}

function KV({ k, children }: { k: string; children: ReactNode }) {
  return (
    <div className="flex w-full items-center justify-between gap-3">
      <dt className="text-subtext-color">{k}</dt>
      <dd>{children}</dd>
    </div>
  );
}

const PROVIDER_LABEL: Record<string, string> = { gemini: 'Gemini', openai: 'OpenAI' };
const providerLabel = (p?: string) => (p ? PROVIDER_LABEL[p] ?? p : 'Chưa cấu hình');

// ---------------------------------------------------------------- Người dùng

const ROLES: RoleName[] = ['SUPER_ADMIN', 'ADMIN', 'DEVELOPER'];
const initials = (name: string) => {
  const w = name.trim().split(/\s+/).filter(Boolean);
  return ((w[0]?.[0] ?? '?') + (w.length > 1 ? w[w.length - 1][0] : '')).toUpperCase();
};
/** Độ rộng cột dùng chung cho hàng tiêu đề và từng dòng. */
const COL = { role: 'w-28 flex-none', status: 'w-28 flex-none', login: 'w-36 flex-none', ai: 'w-20 flex-none', act: 'w-80 flex-none' };

function Users() {
  const { user } = useAuth();
  const sa = isSuperAdmin(user?.role);
  const [q, setQ] = useState('');
  const [role, setRole] = useState('');
  const [locked, setLocked] = useState(false);
  const [page, setPage] = useState(0);
  const list = useQuery({
    queryKey: ['admin-users', q, role, locked, page],
    queryFn: () => api.adminUsers({ q: q.trim() || undefined, role: role || undefined, locked: locked ? true : undefined, page, size: 20 }),
    placeholderData: (prev) => prev,
  });
  const reset = (fn: () => void) => { fn(); setPage(0); };

  return (
    <div className="flex flex-col gap-4">
      <div className="flex w-full flex-col gap-3">
        <div className="flex w-full flex-wrap items-center gap-3">
          <input type="search" value={q} onChange={(e) => reset(() => setQ(e.target.value))} placeholder="Tìm theo email hoặc tên"
            aria-label="Tìm người dùng" className={cx(INPUT, 'w-80 mobile:w-full')} />
          <div className="flex flex-wrap items-center gap-2">
            <FilterChip active={role === ''} onClick={() => reset(() => setRole(''))}>Mọi vai trò</FilterChip>
            {ROLES.map((r) => <FilterChip key={r} active={role === r} onClick={() => reset(() => setRole(r))}>{ROLE_LABEL[r]}</FilterChip>)}
          </div>
          <span aria-hidden className="h-6 w-px flex-none bg-neutral-border mobile:hidden" />
          <FilterChip active={locked} onClick={() => reset(() => setLocked(!locked))}>Đang bị khoá</FilterChip>
          {list.data && <span className="ml-auto text-body text-subtext-color">{num(list.data.totalItems)} người dùng</span>}
        </div>
        <p className="text-caption text-tertiary-font">
          {sa ? 'Super Admin: khoá/mở khoá, đặt lại lượt AI và đổi vai trò mọi tài khoản trừ chính mình. Admin chỉ thao tác được với tài khoản Developer.'
            : 'Admin: chỉ khoá/mở khoá và đặt lại lượt AI cho tài khoản Developer.'}
        </p>
      </div>

      <Async q={list} rows={4} empty={(d) => d.items.length === 0
        ? <p className={cx(CARD, 'px-5 py-10 text-center text-body text-tertiary-font')}>Không có người dùng phù hợp.</p> : null}>
        {(d) => (
          <>
            <div className={cx(CARD, 'flex w-full flex-col overflow-hidden')}>
              <div className="flex w-full items-center gap-4 border-b border-neutral-border bg-subtle-background px-5 py-2.5 text-caption-bold text-subtext-color mobile:hidden">
                <span className="min-w-0 flex-1">Người dùng</span>
                <span className={COL.role}>Vai trò</span>
                <span className={COL.status}>Trạng thái</span>
                <span className={COL.login}>Đăng nhập gần nhất</span>
                <span className={COL.ai}>AI hôm nay</span>
                <span className={cx(COL.act, 'text-right')}>Thao tác</span>
              </div>
              {d.items.map((u) => <UserRow key={u.id} u={u} sa={sa} self={u.id === user?.id} />)}
            </div>
            <Pager d={d} unit="người dùng" onPage={setPage} />
          </>
        )}
      </Async>
    </div>
  );
}

function UserRow({ u, sa, self }: { u: AdminUserRow; sa: boolean; self: boolean }) {
  const qc = useQueryClient();
  const [mode, setMode] = useState<'none' | 'lock' | 'role'>('none');
  const [reason, setReason] = useState('');
  const [newRole, setNewRole] = useState<RoleName>(u.role);
  const act = useMutation({
    mutationFn: (fn: () => Promise<AdminUserRow>) => fn(),
    onSuccess: () => {
      setMode('none'); setReason('');
      for (const k of ['admin-users', 'admin-stats', 'admin-audit']) qc.invalidateQueries({ queryKey: [k] });
    },
  });
  const toggle = (m: 'lock' | 'role') => { act.reset(); setNewRole(u.role); setMode(mode === m ? 'none' : m); };
  const canRole = sa && u.canChangeRole;
  const open = mode !== 'none';

  return (
    <div className={cx('flex w-full flex-col border-b border-neutral-border last:border-b-0', open && 'bg-subtle-background')}>
      <div className="flex w-full items-center gap-4 px-5 py-3 mobile:flex-wrap mobile:gap-x-3 mobile:gap-y-2 mobile:px-4">
        <div className="flex min-w-0 flex-1 items-center gap-3 mobile:basis-full">
          <span aria-hidden className={cx('flex h-8 w-8 flex-none items-center justify-center rounded-full text-caption-bold',
            self ? 'bg-brand-100 text-brand-700' : u.locked ? 'bg-error-50 text-error-800' : 'bg-neutral-100 text-neutral-700')}>{initials(u.displayName)}</span>
          <div className="flex min-w-0 flex-col">
            <span className="truncate text-body-bold text-default-font">{u.displayName}{self ? ' (bạn)' : ''}</span>
            <span className="truncate text-caption text-subtext-color">{u.email}</span>
            {u.locked && u.lockedReason && <span className="text-caption text-error-800">Lý do: {u.lockedReason} · khoá {fmtShort(u.lockedAt)}</span>}
          </div>
        </div>
        <div className={cx(COL.role, 'mobile:w-auto')}><RoleBadge role={u.role} /></div>
        <div className={cx(COL.status, 'mobile:w-auto')}>{u.locked ? <Pill tone="error">Đã khoá</Pill> : <Pill tone="success">Hoạt động</Pill>}</div>
        <span className={cx(COL.login, 'text-body text-subtext-color mobile:w-auto')} title={`Đăng ký ${fmt(u.createdAt)}`}>
          <span className="hidden mobile:inline">Đăng nhập </span>{fmtShort(u.lastLoginAt)}
        </span>
        <span className={cx(COL.ai, 'text-body text-default-font mobile:w-auto')}><span className="hidden mobile:inline">AI hôm nay: </span>{u.aiUsedToday}</span>
        <div className={cx(COL.act, 'flex items-center justify-end gap-1 mobile:basis-full mobile:justify-start')}>
          {self ? <span className="text-caption text-tertiary-font">Không thao tác trên chính mình</span>
            : !u.canManage && !canRole ? <span className="text-caption text-tertiary-font">Không có quyền thao tác</span>
            : (
              <>
                {canRole && <Button size="sm" variant="ghost" aria-expanded={mode === 'role'} onClick={() => toggle('role')}>Đổi vai trò</Button>}
                {u.canManage && !u.locked && (
                  <Button size="sm" variant="ghost" loading={act.isPending && mode === 'none'}
                    onClick={() => { if (confirm(`Đặt lại lượt AI hôm nay cho ${u.email}?`)) act.mutate(() => api.adminResetQuota(u.id)); }}>Đặt lại lượt AI</Button>
                )}
                {u.canManage && (u.locked
                  ? <Button size="sm" loading={act.isPending && mode === 'none'} onClick={() => act.mutate(() => api.adminUnlock(u.id))}>Mở khoá</Button>
                  : <Button size="sm" aria-expanded={mode === 'lock'} onClick={() => toggle('lock')}>Khoá</Button>)}
              </>
            )}
        </div>
      </div>

      {mode === 'lock' && (
        <div className="flex w-full flex-col gap-2 pb-4 pl-16 pr-5 mobile:px-4">
          <span className="text-body-bold text-default-font">Khoá tài khoản {u.email}</span>
          <div className="flex w-full items-center gap-2 mobile:flex-wrap">
            <input autoFocus value={reason} onChange={(e) => setReason(e.target.value)} maxLength={500}
              placeholder="Lý do khoá (bắt buộc, người dùng sẽ thấy khi đăng nhập)" aria-label="Lý do khoá" className={cx(INPUT, 'min-w-0 flex-1 mobile:basis-full')} />
            <Button variant="ghost" onClick={() => setMode('none')}>Huỷ</Button>
            <Button variant="danger" disabled={!reason.trim()} loading={act.isPending} onClick={() => act.mutate(() => api.adminLock(u.id, reason.trim()))}>Xác nhận khoá</Button>
          </div>
          <span className="text-caption text-tertiary-font">Người này bị đăng xuất khỏi mọi thiết bị.</span>
        </div>
      )}

      {mode === 'role' && (
        <div className="flex w-full flex-col gap-2 pb-4 pl-16 pr-5 mobile:px-4">
          <span className="text-body-bold text-default-font">Đổi vai trò cho {u.email}</span>
          <div className="flex w-full flex-wrap items-center gap-2" role="radiogroup" aria-label="Vai trò mới">
            {ROLES.map((r) => (
              <FilterChip key={r} active={newRole === r} onClick={() => setNewRole(r)}>
                {ROLE_LABEL[r]}{r === u.role ? ' (hiện tại)' : ''}
              </FilterChip>
            ))}
            <div className="ml-auto flex items-center gap-2">
              <Button variant="ghost" onClick={() => setMode('none')}>Huỷ</Button>
              <Button variant="primary" disabled={newRole === u.role} loading={act.isPending}
                onClick={() => act.mutate(() => api.adminSetRole(u.id, newRole))}>Lưu vai trò</Button>
            </div>
          </div>
          <span className="text-caption text-tertiary-font">Người này sẽ phải đăng nhập lại. Không thể hạ vai trò Super Admin cuối cùng.</span>
        </div>
      )}

      {act.isError && <div className="px-5 pb-3 mobile:px-4"><ErrorLine error={act.error} /></div>}
    </div>
  );
}

// ---------------------------------------------------------------- Báo cáo câu hỏi AI

function Reports() {
  const stats = useStats();
  const [status, setStatus] = useState('OPEN');
  const [page, setPage] = useState(0);
  const list = useQuery({ queryKey: ['admin-reports', status, page], queryFn: () => api.adminReports(status, page) });
  const open = stats.data?.openReports;
  const tabs = [
    { v: 'OPEN', label: open ? `Chờ xử lý (${open})` : 'Chờ xử lý' }, { v: 'RESOLVED', label: 'Đã xử lý' },
    { v: 'DISMISSED', label: 'Bỏ qua' }, { v: 'ALL', label: 'Tất cả' },
  ];
  return (
    <div className="flex flex-col gap-4">
      <div className="flex w-full flex-wrap items-center gap-2">
        {tabs.map((t) => <FilterChip key={t.v} active={status === t.v} onClick={() => { setStatus(t.v); setPage(0); }}>{t.label}</FilterChip>)}
        <span className="ml-auto text-caption text-tertiary-font">Người học báo câu hỏi do AI soạn bị sai hoặc khó hiểu. Mới nhất ở trên.</span>
      </div>
      <Async q={list} rows={3} empty={(d) => d.items.length === 0
        ? <p className={cx(CARD, 'px-5 py-10 text-center text-body text-tertiary-font')}>Không có báo cáo nào.</p> : null}>
        {(d) => (
          <>
            <div className="flex flex-col gap-4">{d.items.map((r) => <ReportCard key={r.id} r={r} />)}</div>
            <Pager d={d} unit="báo cáo" onPage={setPage} />
          </>
        )}
      </Async>
    </div>
  );
}

const isLevel = (l: string | null): l is LevelSlug => !!l && LEVELS.some((x) => x.slug === l);

function ReportCard({ r }: { r: AdminReportRow }) {
  const qc = useQueryClient();
  const [expanded, setExpanded] = useState(false);
  const [note, setNote] = useState('');
  const resolve = useMutation({
    mutationFn: (st: 'RESOLVED' | 'DISMISSED') => api.adminResolveReport(r.id, st, note.trim()),
    onSuccess: () => { for (const k of ['admin-reports', 'admin-stats', 'admin-audit']) qc.invalidateQueries({ queryKey: [k] }); },
  });
  const isOpen = r.status === 'OPEN';
  const hasAnswer = !!r.modelAnswer || r.keyPoints.length > 0;

  return (
    <article className={cx(CARD, 'flex w-full flex-col gap-4 px-6 py-5 mobile:px-4')}>
      <div className="flex w-full flex-wrap items-center gap-2">
        {r.topic && <span className="inline-flex h-6 items-center rounded-md bg-neutral-100 px-2 text-caption text-neutral-700">{topicName(r.topic)}</span>}
        {isLevel(r.level) && <LevelBadge level={r.level} />}
        <span className="ml-auto text-caption text-subtext-color">Báo bởi {r.reporterEmail ?? '—'} · {fmtShort(r.createdAt)}</span>
      </div>
      {r.question && <div className="font-semibold text-default-font"><MarkdownInline source={r.question} /></div>}
      <div className="flex w-full flex-col gap-1 rounded-lg border border-warning-100 bg-warning-50 px-4 py-3">
        <span className="text-caption-bold text-warning-800">Lý do báo cáo</span>
        <span className="whitespace-pre-line text-body text-default-font">{r.reason}</span>
      </div>

      {expanded && hasAnswer && (
        <div className="flex w-full flex-col gap-3 rounded-lg border border-neutral-border bg-subtle-background px-4 py-3">
          <div className="flex w-full items-center justify-between">
            <span className="text-body-bold text-default-font">Đáp án mẫu AI đã sinh</span>
            <Button size="sm" variant="ghost" onClick={() => setExpanded(false)}>Thu gọn</Button>
          </div>
          {r.modelAnswer && <MarkdownInline source={r.modelAnswer} />}
          {r.keyPoints.length > 0 && (
            <div className="flex flex-col gap-1">
              <span className="text-caption-bold text-subtext-color">Ý chính cần có</span>
              <ul className="list-disc pl-5 text-body text-default-font">{r.keyPoints.map((k) => <li key={k}>{k}</li>)}</ul>
            </div>
          )}
        </div>
      )}

      {isOpen && expanded && (
        <div className="flex w-full items-end gap-2 border-t border-neutral-border pt-4 mobile:flex-wrap">
          <label className="flex min-w-0 flex-1 flex-col gap-1 text-body-bold text-default-font mobile:basis-full">
            Ghi chú xử lý (không bắt buộc)
            <input value={note} onChange={(e) => setNote(e.target.value)} maxLength={1000}
              placeholder="Ví dụ: đã xác nhận sai, sửa prompt" className={cx(INPUT, 'w-full font-normal')} />
          </label>
          <Button variant="ghost" loading={resolve.isPending && resolve.variables === 'DISMISSED'} onClick={() => resolve.mutate('DISMISSED')}>Bỏ qua báo cáo</Button>
          <Button variant="primary" loading={resolve.isPending && resolve.variables === 'RESOLVED'} onClick={() => resolve.mutate('RESOLVED')}>Đánh dấu đã xử lý</Button>
        </div>
      )}

      {(!isOpen || !expanded) && (
        <div className="flex w-full flex-wrap items-center justify-between gap-2 border-t border-neutral-border pt-4">
          {hasAnswer && !expanded
            ? <Button size="sm" variant="ghost" aria-expanded={false} onClick={() => setExpanded(true)}>Xem đáp án mẫu AI đã sinh</Button>
            : <span />}
          {isOpen ? (
            <div className="flex items-center gap-2">
              <Button variant="ghost" loading={resolve.isPending && resolve.variables === 'DISMISSED'} onClick={() => resolve.mutate('DISMISSED')}>Bỏ qua báo cáo</Button>
              <Button loading={resolve.isPending && resolve.variables === 'RESOLVED'} onClick={() => resolve.mutate('RESOLVED')}>Đánh dấu đã xử lý</Button>
            </div>
          ) : (
            <span className="text-caption text-tertiary-font">
              {r.status === 'RESOLVED' ? 'Đã xử lý' : 'Đã bỏ qua'} lúc {fmt(r.resolvedAt)}{r.resolutionNote ? `: ${r.resolutionNote}` : ''}
            </span>
          )}
        </div>
      )}
      {resolve.isError && <ErrorLine error={resolve.error} />}
    </article>
  );
}

// ---------------------------------------------------------------- Cài đặt AI

function AiSettings() {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ['admin-ai-settings'], queryFn: api.adminAiSettings });
  const [enabled, setEnabled] = useState<boolean | null>(null);
  const [limit, setLimit] = useState<string | null>(null);
  const save = useMutation({
    mutationFn: (v: { enabled: boolean; limit: number }) => api.adminUpdateAiSettings(v.enabled, v.limit),
    onSuccess: (d) => {
      qc.setQueryData(['admin-ai-settings'], d); setEnabled(null); setLimit(null);
      qc.invalidateQueries({ queryKey: ['admin-audit'] });
    },
  });

  return (
    <Async q={q} rows={2}>
      {(s) => {
        const en = enabled ?? s.enabled;
        const lim = limit ?? String(s.dailyLimit);
        const valid = /^\d+$/.test(lim) && Number(lim) <= 10000;
        const dirty = en !== s.enabled || (valid && Number(lim) !== s.dailyLimit) || !valid;
        const ro = !s.editable;
        return (
          <div className="flex w-full items-start gap-6 mobile:flex-col">
            <section className={cx(CARD, 'flex min-w-0 flex-1 flex-col overflow-hidden mobile:w-full')} aria-labelledby="ai-form">
              <div className="flex flex-col gap-1 border-b border-neutral-border px-6 py-5 mobile:px-4">
                <h2 id="ai-form" className="text-subheader text-default-font">Luyện tự luận với AI</h2>
                <span className="text-caption text-subtext-color">Thay đổi có hiệu lực ngay, không cần khởi động lại.</span>
              </div>
              <div className="flex items-center justify-between gap-6 border-b border-neutral-border px-6 py-5 mobile:px-4">
                <div className="flex flex-col gap-0.5">
                  <span id="ai-enabled" className="text-body-bold text-default-font">Bật tính năng</span>
                  <span className="text-caption text-subtext-color">Khi tắt, người dùng thấy thông báo tạm ngưng và không tạo được buổi ôn mới.</span>
                </div>
                <button type="button" role="switch" aria-checked={en} aria-labelledby="ai-enabled" disabled={ro}
                  onClick={() => { save.reset(); setEnabled(!en); }}
                  className={cx('flex h-6 w-11 flex-none items-center rounded-full px-0.5 transition-colors disabled:opacity-50',
                    en ? 'justify-end bg-brand-600' : 'justify-start bg-neutral-300')}>
                  <span className="h-5 w-5 rounded-full bg-white shadow-sm" />
                </button>
              </div>
              <div className="flex items-center justify-between gap-6 border-b border-neutral-border px-6 py-5 mobile:flex-col mobile:items-start mobile:px-4">
                <div className="flex flex-col gap-0.5">
                  <label htmlFor="ai-limit" className="text-body-bold text-default-font">Hạn mức lượt AI mỗi người mỗi ngày</label>
                  <span className="text-caption text-subtext-color">Từ 0 đến 10.000. Làm mới lúc 0 giờ. Super Admin và Admin cũng tính lượt.</span>
                  {!valid && <span className="text-caption text-error-800">Nhập số nguyên từ 0 đến 10.000.</span>}
                </div>
                <input id="ai-limit" type="number" inputMode="numeric" min={0} max={10000} value={lim} disabled={ro}
                  onChange={(e) => { save.reset(); setLimit(e.target.value); }} aria-invalid={!valid} className={cx(INPUT, 'w-32 flex-none')} />
              </div>
              <div className="flex flex-wrap items-center justify-end gap-2 bg-subtle-background px-6 py-4 mobile:px-4">
                <span className="min-w-0 flex-1 text-caption text-tertiary-font">
                  {ro ? 'Chỉ Super Admin được lưu. Bạn đang xem ở chế độ chỉ đọc.' : save.isSuccess ? 'Đã lưu cài đặt.' : 'Chỉ Super Admin được lưu. Admin xem ở chế độ chỉ đọc.'}
                </span>
                {!ro && (
                  <>
                    <Button variant="ghost" disabled={!dirty || save.isPending} onClick={() => { setEnabled(null); setLimit(null); }}>Huỷ thay đổi</Button>
                    <Button variant="primary" disabled={!dirty || !valid} loading={save.isPending}
                      onClick={() => save.mutate({ enabled: en, limit: Number(lim) })}>Lưu cài đặt</Button>
                  </>
                )}
              </div>
              {save.isError && <div className="px-6 pb-4 mobile:px-4"><ErrorLine error={save.error} /></div>}
            </section>

            <section className={cx(CARD, 'flex w-96 flex-none flex-col gap-4 px-6 py-5 mobile:w-full mobile:px-4')} aria-labelledby="ai-model">
              <div className="flex flex-col gap-1">
                <h2 id="ai-model" className="text-subheader text-default-font">Mô hình AI</h2>
                <span className="text-caption text-subtext-color">Chỉ đọc. Đổi trong file .env rồi khởi động lại backend.</span>
              </div>
              <dl className="flex flex-col gap-3 text-body">
                <KV k="Nhà cung cấp"><span className="text-body-bold text-default-font">{providerLabel(s.providers[0])}</span></KV>
                <KV k="Model chính"><span className="font-mono text-default-font">{s.primaryModel}</span></KV>
                <KV k="Dự phòng">{s.providers.length > 1
                  ? <span className="text-body-bold text-default-font">{s.providers.slice(1).map(providerLabel).join(', ')}</span>
                  : <span className="text-tertiary-font">Không có</span>}</KV>
              </dl>
              <div className="flex flex-col gap-1 rounded-lg bg-subtle-background px-4 py-3">
                <span className="text-caption-bold text-default-font">Biến môi trường liên quan</span>
                <code className="break-words font-mono text-[13px] leading-5 text-subtext-color">TUTOR_AI_PROVIDERS, GEMINI_MODEL, GEMINI_API_KEY</code>
              </div>
            </section>
          </div>
        );
      }}
    </Async>
  );
}

// ---------------------------------------------------------------- Nhật ký

const ACTION: Record<string, { label: string; tone: 'success' | 'error' | 'warning' | 'info' | 'neutral' }> = {
  LOCK_USER: { label: 'Khoá tài khoản', tone: 'error' },
  UNLOCK_USER: { label: 'Mở khoá tài khoản', tone: 'success' },
  RESET_AI_QUOTA: { label: 'Đặt lại lượt AI', tone: 'warning' },
  CHANGE_ROLE: { label: 'Đổi vai trò', tone: 'info' },
  RELOAD_CONTENT: { label: 'Nạp lại nội dung', tone: 'neutral' },
  RESOLVE_REPORT: { label: 'Xử lý báo cáo AI', tone: 'success' },
  UPDATE_AI_SETTINGS: { label: 'Sửa cài đặt AI', tone: 'info' },
};

function Audit() {
  const { user } = useAuth();
  const [page, setPage] = useState(0);
  const q = useQuery({ queryKey: ['admin-audit', page], queryFn: () => api.adminAudit(page), placeholderData: (prev) => prev });
  return (
    <div className="flex flex-col gap-4">
      <p className="text-body text-subtext-color">
        {isSuperAdmin(user?.role) ? 'Toàn bộ thao tác quản trị, mới nhất ở trên.' : 'Các thao tác quản trị của bạn, mới nhất ở trên.'}
      </p>
      <Async q={q} rows={4} empty={(d) => d.items.length === 0
        ? <p className={cx(CARD, 'px-5 py-10 text-center text-body text-tertiary-font')}>Chưa có thao tác nào.</p> : null}>
        {(d) => (
          <>
            <div className={cx(CARD, 'w-full overflow-x-auto')}>
              <table className="w-full min-w-[880px] text-left text-body">
                <thead className="border-b border-neutral-border bg-subtle-background text-caption-bold text-subtext-color">
                  <tr>
                    <th scope="col" className="w-32 px-5 py-2.5 font-semibold">Thời gian</th>
                    <th scope="col" className="w-64 px-3 py-2.5 font-semibold">Người thực hiện</th>
                    <th scope="col" className="w-44 px-3 py-2.5 font-semibold">Thao tác</th>
                    <th scope="col" className="w-56 px-3 py-2.5 font-semibold">Đối tượng</th>
                    <th scope="col" className="px-3 py-2.5 pr-5 font-semibold">Chi tiết</th>
                  </tr>
                </thead>
                <tbody>
                  {d.items.map((a) => {
                    const meta = ACTION[a.action] ?? { label: a.action, tone: 'neutral' as const };
                    return (
                      <tr key={a.id} className="border-b border-neutral-border align-middle last:border-b-0">
                        <td className="whitespace-nowrap px-5 py-3 text-subtext-color">{fmtShort(a.createdAt)}</td>
                        <td className="px-3 py-3">
                          <div className="flex flex-col">
                            <span className="text-default-font">{a.actorEmail}</span>
                            <span className="text-caption text-tertiary-font">{roleLabel(a.actorRole)}</span>
                          </div>
                        </td>
                        <td className="px-3 py-3"><Pill tone={meta.tone}>{meta.label}</Pill></td>
                        <td className={cx('px-3 py-3', a.targetEmail ? 'text-default-font' : 'text-tertiary-font')}>{a.targetEmail ?? 'Không có'}</td>
                        <td className="px-3 py-3 pr-5 text-subtext-color">{a.detail ?? ''}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
            <Pager d={d} unit="thao tác" onPage={setPage} />
          </>
        )}
      </Async>
    </div>
  );
}
