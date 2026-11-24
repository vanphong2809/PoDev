import { useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import type { ActivityItem, ActivityType, AdminUserDetail, AdminUserOverview } from '../api/types';
import { FilterChip } from '../components/FilterChips';
import { Async, Button, cx } from '../components/ui';

/*
 * Trang Hoạt động của một người dùng (Subframe: Web/Admin/Người dùng/Hoạt động, docs/USER_ACTIVITY_PLAN.md).
 * Chỉ xem: số liệu như trang chủ của người đó (giờ Việt Nam) và nhật ký hoạt động học 90 ngày.
 */

const CARD = 'rounded-xl border border-neutral-border bg-surface-card';
const pad = (n: number) => String(n).padStart(2, '0');
const fmtShort = (s: string | null) => {
  if (!s) return '—';
  const d = new Date(s);
  return `${pad(d.getDate())}/${pad(d.getMonth() + 1)} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
};
const fmtDay = (iso: string) => { const [, m, d] = iso.split('-'); return `${d}/${m}`; };
const minutes = (sec: number) => Math.round(sec / 60);
const hm = (sec: number) => { const m = minutes(sec); return m >= 60 ? `${Math.floor(m / 60)} giờ ${m % 60} phút` : `${m} phút`; };

const TYPES: { v: ActivityType | null; label: string }[] = [
  { v: null, label: 'Tất cả' }, { v: 'REVIEW', label: 'Ôn thẻ' }, { v: 'ARTICLE', label: 'Đọc bài' }, { v: 'EXAM', label: 'Bài thi' },
  { v: 'MOCK', label: 'Phỏng vấn thử' }, { v: 'TUTOR', label: 'Ôn với AI' }, { v: 'QUIZ', label: 'Trắc nghiệm' }, { v: 'LOGIN', label: 'Đăng nhập' },
];
const TYPE_STYLE: Record<ActivityType, string> = {
  REVIEW: 'bg-brand-50 text-brand-700', ARTICLE: 'bg-info-100 text-info-800', EXAM: 'bg-warning-100 text-warning-800',
  MOCK: 'bg-success-100 text-success-800', TUTOR: 'bg-neutral-100 text-neutral-700', QUIZ: 'bg-info-50 text-info-800',
  LOGIN: 'border border-neutral-border text-neutral-700',
};
const typeLabel = (t: ActivityType) => TYPES.find((x) => x.v === t)?.label ?? t;

export default function UserActivityPage({ id, renderUser }: { id: string; renderUser: (d: AdminUserDetail) => ReactNode }) {
  const detail = useQuery({ queryKey: ['admin-user', id], queryFn: () => api.adminUserDetail(id) });
  return (
    <div className="flex flex-col gap-6">
      <nav aria-label="Vị trí" className="flex items-center gap-2 text-body">
        <Link to="/admin/users" className="text-brand-700 hover:underline">Người dùng</Link>
        <span className="text-tertiary-font">/</span>
        <span className="text-subtext-color">{detail.data?.user.displayName ?? '…'}</span>
      </nav>
      <Async q={detail} rows={1}>
        {(d) => (
          <>
            <div className={cx(CARD, 'flex w-full flex-col overflow-hidden')}>{renderUser(d)}</div>
            <p className="-mt-3 text-caption text-tertiary-font">
              Chỉ xem. Số liệu tính theo giờ Việt Nam, giống trang chủ của người này; mở trang này không tính là hoạt động của họ.
              {d.interviewDate ? ` Ngày phỏng vấn: ${fmtDay(d.interviewDate)}.` : ''}
            </p>
            {d.canViewActivity
              ? <><Overview id={id} /><ActivityLog id={id} /></>
              : <p className={cx(CARD, 'px-5 py-10 text-center text-body text-tertiary-font')}>
                  Bạn không xem được hoạt động của tài khoản này (Super Admin, hoặc tài khoản có quyền nhạy cảm mà bạn không có).
                </p>}
          </>
        )}
      </Async>
    </div>
  );
}

// ---------------------------------------------------------------- số liệu như trang chủ

function Stat({ label, value, hint, warn }: { label: string; value: string; hint: string; warn?: boolean }) {
  return (
    <div className={cx('flex flex-col items-start gap-1 rounded-xl border px-5 py-4', warn ? 'border-warning-100 bg-warning-50' : 'border-neutral-border bg-surface-card')}>
      <span className={cx('text-caption', warn ? 'text-warning-800' : 'text-subtext-color')}>{label}</span>
      <span className={cx('text-heading-1', warn ? 'text-warning-800' : 'text-default-font')}>{value}</span>
      <span className={cx('text-caption', warn ? 'text-warning-800' : 'text-tertiary-font')}>{hint}</span>
    </div>
  );
}

function Overview({ id }: { id: string }) {
  const q = useQuery({ queryKey: ['admin-user-overview', id], queryFn: () => api.adminUserOverview(id) });
  return <Async q={q} rows={3}>{(o) => <OverviewBody o={o} />}</Async>;
}

function OverviewBody({ o }: { o: AdminUserOverview }) {
  const d = o.dashboard;
  const p = o.progress;
  const goalPct = d.dailyGoalMinutes > 0 ? Math.round((d.todaySeconds / 60 / d.dailyGoalMinutes) * 100) : 0;
  const max = Math.max(1, ...o.last14Days.map((x) => x.studySeconds));
  const total = o.last14Days.reduce((n, x) => n + x.studySeconds, 0);
  const today = o.last14Days[o.last14Days.length - 1];
  const topics = [...p.byTopic].filter((t) => t.totalQuestions > 0)
    .sort((a, b) => (b.mastered + b.learning) - (a.mastered + a.learning));
  const [allTopics, setAllTopics] = useState(false);
  const shown = allTopics ? topics : topics.slice(0, 6);

  return (
    <>
      <div className="grid w-full grid-cols-4 gap-4 mobile:grid-cols-2 mobile:gap-3">
        <Stat label="Chuỗi ngày học" value={`${d.streakDays} ngày`} hint={`Dài nhất ${d.longestStreakDays} ngày`} />
        <Stat label="Học hôm nay" value={`${minutes(d.todaySeconds)} / ${d.dailyGoalMinutes} phút`} hint={`Đạt ${goalPct}% mục tiêu ngày`} />
        <Stat label="Thẻ đến hạn" value={String(d.dueCount)} hint={d.dueCount > 0 ? `Hàng đợi ${d.queueSize} thẻ (~${d.queueMinutes} phút)` : 'Không có thẻ đến hạn'} warn={d.dueCount > 0} />
        <Stat label="Câu hỏi đã nắm chắc" value={`${p.mastered} / ${p.totalQuestions}`} hint={`${p.learning} đang học · ${p.articlesRead} bài viết đã đọc`} />
      </div>

      <div className="flex w-full items-stretch gap-4 mobile:flex-col">
        <section className={cx(CARD, 'flex min-w-0 flex-1 flex-col gap-4 px-6 py-5 mobile:px-4')} aria-labelledby="ua-14">
          <div className="flex w-full flex-wrap items-center justify-between gap-2">
            <h2 id="ua-14" className="text-subheader text-default-font">Hoạt động 14 ngày</h2>
            <span className="text-caption text-subtext-color">Phút học mỗi ngày · tổng {hm(total)}</span>
          </div>
          <div className="flex h-36 w-full items-end gap-2 border-b border-neutral-border" role="img"
            aria-label={`Phút học 14 ngày: ${o.last14Days.map((x) => `${fmtDay(x.date)} ${minutes(x.studySeconds)} phút`).join(', ')}`}>
            {o.last14Days.map((x, i) => (
              <div key={x.date} title={`${fmtDay(x.date)}: ${minutes(x.studySeconds)} phút, ${x.reviews} thẻ đã ôn`}
                className={cx('min-w-0 flex-1 rounded-t-sm', x.studySeconds === 0 ? 'bg-neutral-200' : i === o.last14Days.length - 1 ? 'bg-brand-600' : 'bg-brand-200')}
                style={{ height: `${Math.max(2, Math.round((x.studySeconds / max) * 100))}%` }} />
            ))}
          </div>
          <div className="flex w-full justify-between text-caption text-tertiary-font">
            <span>{fmtDay(o.last14Days[0].date)}</span>
            <span>Hôm nay {fmtDay(today.date)}: {minutes(today.studySeconds)} phút, {today.reviews} thẻ đã ôn</span>
          </div>
        </section>

        <section className={cx(CARD, 'flex w-96 flex-none flex-col gap-3 px-6 py-5 mobile:w-full mobile:px-4')} aria-labelledby="ua-read">
          <span id="ua-read" className="text-caption-bold text-subtext-color">Đang đọc dở</span>
          {d.continueReading ? (
            <>
              <span className="text-subheader text-default-font">{d.continueReading.article.title}</span>
              <span className="text-caption text-subtext-color">{d.continueReading.article.readTimeMin} phút đọc · đã đọc {d.continueReading.percent}%</span>
              <div className="h-2 w-full rounded-full bg-neutral-200"><div className="h-2 rounded-full bg-brand-600" style={{ width: `${d.continueReading.percent}%` }} /></div>
            </>
          ) : <span className="text-body text-tertiary-font">Không có bài nào đang đọc dở.</span>}
          <div className="flex w-full flex-col gap-1 border-t border-neutral-border pt-3 text-caption text-subtext-color">
            <span>Hàng đợi ôn hôm nay: {d.queueSize} thẻ (~{d.queueMinutes} phút)</span>
            <span>Phỏng vấn thử gần nhất: {o.lastMock ? `${o.lastMock.result} (${fmtShort(o.lastMock.at)})` : 'chưa có'}</span>
            <span>Bài thi gần nhất: {o.lastExam ? `${o.lastExam.result} (${fmtShort(o.lastExam.at)})` : 'chưa có'}</span>
          </div>
        </section>
      </div>

      <section className={cx(CARD, 'flex w-full flex-col gap-3 px-6 py-5 mobile:px-4')} aria-labelledby="ua-topics">
        <div className="flex w-full flex-wrap items-center justify-between gap-2">
          <h2 id="ua-topics" className="text-subheader text-default-font">Tiến độ theo chủ đề</h2>
          <span className="text-caption text-subtext-color">Đã nắm chắc / tổng câu hỏi · thẻ đến hạn</span>
        </div>
        <div className="grid w-full grid-cols-3 gap-x-8 gap-y-3 mobile:grid-cols-1">
          {shown.map((t) => (
            <div key={t.topic} className="flex flex-col gap-1">
              <div className="flex w-full justify-between gap-2">
                <span className="text-body text-default-font">{t.name}</span>
                <span className="text-caption text-subtext-color">{t.mastered}/{t.totalQuestions} · {t.due} đến hạn</span>
              </div>
              <div className="h-2 w-full rounded-full bg-neutral-200">
                <div className="h-2 rounded-full bg-brand-600" style={{ width: `${Math.round((t.mastered / t.totalQuestions) * 100)}%` }} />
              </div>
            </div>
          ))}
        </div>
        {topics.length > 6 && (
          <button type="button" className="self-start text-caption text-brand-700 hover:underline" onClick={() => setAllTopics(!allTopics)}>
            {allTopics ? 'Thu gọn' : `Xem tất cả ${topics.length} chủ đề`}
          </button>
        )}
      </section>
    </>
  );
}

// ---------------------------------------------------------------- nhật ký hoạt động

function ActivityLog({ id }: { id: string }) {
  const [type, setType] = useState<ActivityType | null>(null);
  const [page, setPage] = useState(0);
  const q = useQuery({
    queryKey: ['admin-user-activity', id, type, page],
    queryFn: () => api.adminUserActivity(id, type, page),
    placeholderData: (prev) => prev,
  });
  return (
    <section className="flex w-full flex-col gap-3" aria-labelledby="ua-log">
      <div className="flex w-full flex-wrap items-end justify-between gap-3">
        <div className="flex flex-col gap-1">
          <h2 id="ua-log" className="text-subheader text-default-font">Nhật ký hoạt động học</h2>
          <span className="text-caption text-subtext-color">Mới nhất ở trên, 90 ngày gần nhất. Một buổi ôn thẻ là một dòng, không phải từng thẻ.</span>
        </div>
        <div className="flex flex-wrap justify-end gap-2">
          {TYPES.map((t) => <FilterChip key={t.label} active={type === t.v} onClick={() => { setType(t.v); setPage(0); }}>{t.label}</FilterChip>)}
        </div>
      </div>
      <Async q={q} rows={4} empty={(d) => d.items.length === 0
        ? <p className={cx(CARD, 'px-5 py-10 text-center text-body text-tertiary-font')}>Chưa có hoạt động nào trong 90 ngày gần nhất.</p> : null}>
        {(d) => (
          <>
            <div className={cx(CARD, 'w-full overflow-x-auto')}>
              <table className="w-full min-w-[760px] text-left text-body">
                <thead className="border-b border-neutral-border bg-subtle-background text-caption-bold text-subtext-color">
                  <tr>
                    <th scope="col" className="w-32 px-5 py-2.5 font-semibold">Thời gian</th>
                    <th scope="col" className="w-36 px-3 py-2.5 font-semibold">Loại</th>
                    <th scope="col" className="px-3 py-2.5 font-semibold">Nội dung</th>
                    <th scope="col" className="w-64 px-3 py-2.5 pr-5 font-semibold">Kết quả</th>
                  </tr>
                </thead>
                <tbody>
                  {d.items.map((a: ActivityItem, i) => (
                    <tr key={`${a.type}-${a.at}-${i}`} className="border-b border-neutral-border last:border-b-0">
                      <td className="whitespace-nowrap px-5 py-3 text-subtext-color">{fmtShort(a.at)}</td>
                      <td className="px-3 py-3"><span className={cx('inline-flex whitespace-nowrap rounded-md px-2 py-0.5 text-caption-bold', TYPE_STYLE[a.type])}>{typeLabel(a.type)}</span></td>
                      <td className="px-3 py-3 text-default-font">{a.title}</td>
                      <td className="px-3 py-3 pr-5 text-subtext-color">{a.result}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <div className="flex w-full flex-wrap items-center justify-between gap-3">
              <span className="text-body text-subtext-color">
                Hiển thị {d.page * d.size + 1}–{d.page * d.size + d.items.length} trong {d.totalItems} hoạt động
              </span>
              {d.totalPages > 1 && (
                <nav className="flex items-center gap-2" aria-label="Phân trang">
                  <Button size="sm" disabled={d.page <= 0} onClick={() => setPage(d.page - 1)}>Trang trước</Button>
                  <span className="text-body text-default-font">Trang {d.page + 1} / {d.totalPages}</span>
                  <Button size="sm" disabled={d.page >= d.totalPages - 1} onClick={() => setPage(d.page + 1)}>Trang sau</Button>
                </nav>
              )}
            </div>
          </>
        )}
      </Async>
    </section>
  );
}
