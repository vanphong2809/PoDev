import { useState } from 'react';
import { useAuth } from '../auth/AuthContext';
import { useTheme, type ThemeMode } from '../lib/useTheme';
import { useDashboard, usePrefs } from '../lib/hooks';
import { LEVELS } from '../lib/labels';
import { isStaff, roleLabel } from '../lib/roles';
import { Button, Card, LinkButton, PageHeader, cx } from '../components/ui';
import { useQueryClient } from '@tanstack/react-query';
import { api, ApiError, request } from '../api/client';

const MODES: { v: ThemeMode; label: string }[] = [{ v: 'light', label: 'Sáng' }, { v: 'dark', label: 'Tối' }, { v: 'system', label: 'Theo hệ thống' }];

function Seg<T extends string | number>({ value, options, onChange, label }: { value: T; options: { v: T; label: string }[]; onChange: (v: T) => void; label: string }) {
  return <div role="group" aria-label={label} className="inline-flex rounded-lg border border-neutral-border bg-subtle-background p-1">
    {options.map((o) => <button key={String(o.v)} aria-pressed={value === o.v} onClick={() => onChange(o.v)}
      className={cx('h-8 rounded-md px-3 text-body', value === o.v ? 'bg-surface-card font-semibold text-default-font shadow-sm' : 'text-subtext-color')}>{o.label}</button>)}
  </div>;
}


const GOAL_MINUTES = [15, 30, 45, 60, 90];

/** Mục tiêu học mỗi ngày (phút) và ngày phỏng vấn, lưu trên máy chủ. */
function GoalsCard() {
  const d = useDashboard();
  const qc = useQueryClient();
  const [err, setErr] = useState<string | null>(null);
  const save = async (minutes: number, date: string | null) => {
    setErr(null);
    try { await api.saveGoals(minutes, date); await qc.invalidateQueries({ queryKey: ['dashboard'] }); }
    catch (e) { setErr(e instanceof ApiError ? e.message : 'Không lưu được, thử lại.'); }
  };
  if (!d.data) return null;
  const { dailyGoalMinutes, interviewDate } = d.data;
  return (
    <Card className="flex flex-col gap-4 p-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div><div className="text-body-bold text-default-font">Mục tiêu mỗi ngày</div><div className="text-caption text-tertiary-font">Số phút học (đọc bài, ôn tập, trắc nghiệm).</div></div>
        <Seg label="Mục tiêu phút mỗi ngày" value={dailyGoalMinutes} options={GOAL_MINUTES.map((n) => ({ v: n, label: `${n}'` }))} onChange={(v) => save(v, interviewDate)} />
      </div>
      <label className="flex flex-wrap items-center justify-between gap-3">
        <span><span className="block text-body-bold text-default-font">Ngày phỏng vấn</span><span className="block text-caption text-tertiary-font">Hiện số ngày còn lại ở trang chủ. Để trống nếu chưa có.</span></span>
        <input type="date" value={interviewDate ?? ''} onChange={(e) => save(dailyGoalMinutes, e.target.value || null)}
          className="h-10 rounded-md border border-neutral-border bg-surface-card px-3 text-body text-default-font" />
      </label>
      {err && <p role="alert" className="text-caption text-error-600">{err}</p>}
    </Card>
  );
}

export default function Settings() {
  const { user, logout } = useAuth();
  const { mode, setMode } = useTheme();
  const [prefs, setPrefs] = usePrefs();

  return (
    <>
      <PageHeader title="Cài đặt" />
      <div className="flex max-w-2xl flex-col gap-5">
        <Card className="flex items-center justify-between gap-3 p-5"><div><div className="text-body-bold text-default-font">Giao diện</div><div className="text-caption text-tertiary-font">Sáng, tối hoặc theo hệ thống.</div></div>
          <Seg label="Giao diện" value={mode} options={MODES} onChange={setMode} /></Card>
        {user && <>
        <Card className="flex flex-wrap items-center justify-between gap-3 p-5"><div><div className="text-body-bold text-default-font">Trình độ</div><div className="text-caption text-tertiary-font">Lưu trên thiết bị này.</div></div>
          <Seg label="Trình độ" value={prefs.level} options={LEVELS.map((l) => ({ v: l.slug, label: l.name }))} onChange={(v) => setPrefs({ level: v })} /></Card>
        <GoalsCard />
        <Card className="flex items-center justify-between gap-3 p-5"><div><div className="text-body-bold text-default-font">Chủ đề ưu tiên</div><div className="text-caption text-tertiary-font">{prefs.topics.length ? `${prefs.topics.length} chủ đề` : 'Chưa chọn'}</div></div>
          <LinkButton to="/onboarding" size="sm">Thiết lập lại</LinkButton></Card>

        </>}

        {user ? (
          <Card className="p-5">
            <div className="mb-3 text-body-bold text-default-font">Tài khoản</div>
            <div className="text-body text-default-font">{user.displayName}</div><div className="mb-4 text-caption text-tertiary-font">{user.email} · {roleLabel(user.role)}</div>
            <div className="flex flex-wrap gap-2">
              <Button onClick={() => logout()}>Đăng xuất</Button>
              {isStaff(user.role) && <LinkButton to="/admin" variant="secondary">Vào khu Quản trị</LinkButton>}
            </div>
          </Card>
        ) : <LinkButton to="/login" variant="primary" className="self-start">Đăng nhập</LinkButton>}
      </div>
    </>
  );
}
