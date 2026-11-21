import type { DayActivity } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { useProgress } from '../lib/hooks';
import { Async, Card, EmptyState, LinkButton, PageHeader, ProgressBar } from '../components/ui';
import { Link } from 'react-router-dom';

export function ActivityBars({ days }: { days: DayActivity[] }) {
  const max = Math.max(1, ...days.map((d) => d.reviews));
  const total = days.reduce((s, d) => s + d.reviews, 0);
  return (
    <figure>
      <div className="flex h-28 items-end gap-1.5" role="img" aria-label={`${total} lượt ôn trong ${days.length} ngày gần nhất`}>
        {days.map((d) => (
          <div key={d.date} className="flex h-full flex-1 flex-col justify-end" title={`${new Date(d.date).toLocaleDateString('vi-VN')}: ${d.reviews} thẻ`}>
            <div className={d.reviews ? 'rounded-t bg-brand-600' : 'rounded-t bg-neutral-200'} style={{ height: `${d.reviews ? Math.max(6, (d.reviews / max) * 100) : 4}%` }} />
          </div>))}
      </div>
      <figcaption className="mt-2 flex justify-between text-caption text-tertiary-font">
        <span>{days[0] ? new Date(days[0].date).toLocaleDateString('vi-VN', { day: 'numeric', month: 'numeric' }) : ''}</span>
        <span>{total} lượt ôn</span>
        <span>Hôm nay</span>
      </figcaption>
    </figure>
  );
}

export default function Progress() {
  const { user } = useAuth();
  const p = useProgress();
  if (!user) return <><PageHeader title="Tiến độ" /><EmptyState title="Đăng nhập để xem tiến độ" action={<LinkButton to="/login" variant="primary">Đăng nhập</LinkButton>} /></>;
  return (
    <>
      <PageHeader title="Tiến độ" subtitle="Tổng quan việc học của bạn." />
      <Async q={p} rows={3}>
        {(d) => (
          <>
            <div className="mb-6 grid grid-cols-2 gap-3 lg:grid-cols-4">
              {[['Chuỗi hiện tại', `${d.streakDays} ngày`], ['Chuỗi dài nhất', `${d.longestStreakDays} ngày`], ['Ôn hôm nay', `${d.reviewsToday} thẻ`], ['Đến hạn', `${d.due} thẻ`]].map(([l, v]) => (
                <Card key={l} className="p-4"><div className="text-caption text-tertiary-font">{l}</div><div className="mt-1 text-header text-default-font">{v}</div></Card>))}
            </div>
            <Card className="mb-8 p-5">
              <h2 className="mb-1 text-subheader text-default-font">Tổng quan câu hỏi</h2>
              <p className="mb-3 text-body text-subtext-color">{d.mastered} thành thạo · {d.learning} đang học · {d.newCount} chưa học</p>
              <ProgressBar value={d.mastered} max={d.totalQuestions} label="Câu hỏi thành thạo" />
            </Card>
            <h2 className="mb-3 text-subheader text-default-font">14 ngày gần đây</h2>
            <Card className="mb-8 p-5"><ActivityBars days={d.last14Days} /></Card>
            <h2 className="mb-3 text-subheader text-default-font">Theo chủ đề</h2>
            <div className="grid gap-3 md:grid-cols-2">
              {d.byTopic.map((t) => (
                <Link key={t.topic} to={`/topics/${t.topic}`}>
                  <Card className="p-4 transition-shadow hover:shadow-md">
                    <div className="mb-2 flex items-baseline justify-between"><span className="text-body-bold text-default-font">{t.name}</span>
                      <span className="text-caption text-tertiary-font">{t.mastered}/{t.totalQuestions} thành thạo{t.due > 0 ? ` · ${t.due} đến hạn` : ''}</span></div>
                    <ProgressBar value={t.mastered} max={t.totalQuestions} label={t.name} />
                  </Card>
                </Link>))}
            </div>
          </>
        )}
      </Async>
    </>
  );
}
