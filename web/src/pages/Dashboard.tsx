import { Link } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext';
import type { DashboardData, LevelSlug, RecallCell, TopicReadProgress } from '../api/types';
import { useDashboard, usePrefs, useTopicOptions, useTopics } from '../lib/hooks';
import { LEVELS, topicName } from '../lib/labels';
import { callName, greeting } from '../lib/greeting';
import { QuestionBarRow } from '../components/Cards';
import { Async, Card, LevelBadge, LinkButton, PageHeader, ProgressBar, ProgressRing, Skeleton, cx } from '../components/ui';
import { IconFlame } from '../components/icons';
import { P } from '../lib/permissions';

// ------------------------------------------------------------------ khách

function TopicGrid() {
  const topics = useTopics();
  const options = useTopicOptions();
  const info = new Map((topics.data ?? []).map((t) => [t.slug, t]));
  return (
    <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      {options.map((t) => (
        <Link key={t.slug} to={`/topics/${t.slug}`}>
          <Card className="h-full p-4 transition-shadow hover:shadow-md">
            <div className="text-body-bold text-default-font">{t.name}</div>
            <p className="mt-1 line-clamp-2 text-caption text-subtext-color">{t.blurb}</p>
            <div className="mt-3 text-caption text-tertiary-font">
              {topics.isLoading ? <Skeleton className="h-4 w-24" /> : `${info.get(t.slug)?.articleCount ?? 0} bài · ${info.get(t.slug)?.quizCount ?? 0} câu trắc nghiệm`}
            </div>
          </Card>
        </Link>
      ))}
    </div>
  );
}

function GuestDashboard() {
  return (
    <>
      <PageHeader title="InterviewVault" subtitle="Chuẩn bị phỏng vấn Senior Java Backend: bài viết chuyên sâu, bộ câu hỏi và ôn tập ngắt quãng." />
      <Card className="mb-8 flex flex-col items-start gap-3 p-6">
        <div className="flex items-center gap-2 text-default-font"><IconFlame size={18} className="text-brand-600" /><span className="text-subheader">Đọc bài và làm trắc nghiệm không cần tài khoản</span></div>
        <p className="text-body text-default-font">Đăng nhập bằng email để mở thêm: bộ câu hỏi phỏng vấn, ôn tập ngắt quãng, phỏng vấn thử, chuỗi ngày học, mục tiêu hằng ngày, tiến độ theo chủ đề và lưu bài.</p>
        <div className="flex gap-2"><LinkButton to="/register" variant="primary">Tạo tài khoản</LinkButton><LinkButton to="/login">Đăng nhập</LinkButton></div>
      </Card>
      <h2 className="mb-3 text-subheader text-default-font">Chủ đề</h2>
      <TopicGrid />
    </>
  );
}

// ------------------------------------------------------------ đã đăng nhập

function recallStyle(pct: number | null): string {
  if (pct === null) return 'bg-neutral-100 text-tertiary-font';
  if (pct >= 85) return 'bg-brand-primary text-on-brand';
  if (pct >= 60) return 'bg-brand-100 text-brand-700';
  if (pct >= 40) return 'bg-warning-100 text-warning-800';
  return 'bg-error-100 text-error-800';
}

function WeaknessMap({ rows }: { rows: DashboardData['weakness'] }) {
  const byLevel = (cells: RecallCell[], l: LevelSlug) => cells.find((c) => c.level === l);
  return (
    <Card className="p-6">
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-subheader text-default-font">Bản đồ điểm yếu</h2>
          <p className="text-caption text-subtext-color">Tỷ lệ nhớ đúng theo chủ đề và cấp độ (lần chấm gần nhất từ "Nhớ" trở lên) — đỏ là cần ôn thêm</p>
        </div>
        <div className="flex items-center gap-2 text-caption text-subtext-color" aria-hidden>
          Yếu
          {['bg-error-100', 'bg-warning-100', 'bg-brand-100', 'bg-brand-primary'].map((c) => <span key={c} className={cx('h-3 w-4 rounded-sm', c)} />)}
          Vững
        </div>
      </div>
      {rows.length === 0 ? (
        <p className="py-6 text-center text-body text-tertiary-font">Chưa có dữ liệu. Ôn vài thẻ để xem chỗ nào còn yếu.</p>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full min-w-[520px] border-separate border-spacing-y-2 text-left">
            <thead>
              <tr className="text-caption-bold text-tertiary-font">
                <th scope="col" className="w-36 pr-2 font-semibold">CHỦ ĐỀ</th>
                {LEVELS.map((l) => <th key={l.slug} scope="col" className="px-1 text-center font-semibold">{l.name}</th>)}
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.topic}>
                  <th scope="row" className="pr-2 text-body font-normal text-default-font">{r.name}</th>
                  {LEVELS.map((l) => {
                    const c = byLevel(r.levels, l.slug);
                    const pct = c?.recallPercent ?? null;
                    return (
                      <td key={l.slug} className="px-1">
                        <div title={c && c.reviewed > 0 ? `${c.reviewed} câu đã ôn` : 'Chưa ôn câu nào'}
                          className={cx('flex h-9 items-center justify-center rounded-md text-caption-bold', recallStyle(pct))}>
                          {pct === null ? '—' : `${pct}%`}
                        </div>
                      </td>);
                  })}
                </tr>))}
            </tbody>
          </table>
        </div>)}
    </Card>
  );
}

function TopicRings({ topics }: { topics: TopicReadProgress[] }) {
  const [prefs] = usePrefs();
  const pct = (t: TopicReadProgress) => (t.articlesTotal ? Math.round((100 * t.articlesRead) / t.articlesTotal) : 0);
  const shown = [...topics]
    .sort((a, b) => Number(prefs.topics.includes(b.topic)) - Number(prefs.topics.includes(a.topic)) || pct(b) - pct(a))
    .slice(0, 6);
  return (
    <section aria-labelledby="tp">
      <div className="mb-3 flex items-center justify-between">
        <h2 id="tp" className="text-subheader text-default-font">Tiến độ theo chủ đề</h2>
        <Link to="/progress" className="text-body-bold text-brand-700 hover:underline">Xem tất cả</Link>
      </div>
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
        {shown.map((t) => (
          <Link key={t.topic} to={`/topics/${t.topic}`}>
            <Card className="flex h-full flex-col items-center gap-3 px-4 py-5 transition-shadow hover:shadow-md">
              <ProgressRing value={pct(t)} label={`${t.name}: đã đọc ${t.articlesRead}/${t.articlesTotal} bài`} />
              <span className="text-center text-body-bold text-default-font">{t.name}</span>
              <span className="-mt-2 text-caption text-tertiary-font">{t.articlesRead}/{t.articlesTotal} bài</span>
            </Card>
          </Link>))}
      </div>
    </section>
  );
}

function UserDashboard({ d, name }: { d: DashboardData; name: string }) {
  const goalSeconds = d.dailyGoalMinutes * 60;
  const startCount = d.dueCount > 0 ? d.dueCount : d.queueSize;
  const doneMin = Math.floor(d.todaySeconds / 60);
  const cr = d.continueReading;
  return (
    <>
      <div className="mb-8 flex flex-wrap items-end justify-between gap-4">
        <div className="min-w-0">
          <h1 className="text-heading-1 text-default-font mobile:text-header">{greeting(new Date().getHours())}, {name}</h1>
          <p className="mt-1 text-body text-subtext-color">
            {d.dueCount > 0 ? `Hôm nay còn ${d.dueCount} thẻ cần ôn` : 'Hôm nay không có thẻ đến hạn'}{cr ? ' và 1 bài đang đọc dở' : ''}. Mục tiêu: {d.dailyGoalMinutes} phút.
          </p>
          <div className="mt-3 flex max-w-sm items-center gap-3">
            <div className="flex-1"><ProgressBar value={d.todaySeconds} max={goalSeconds} label="Thời gian học hôm nay" /></div>
            <span className="whitespace-nowrap text-caption text-subtext-color">{doneMin}/{d.dailyGoalMinutes} phút</span>
          </div>
        </div>
        {startCount > 0
          ? <LinkButton to="/review" variant="primary" size="lg">{d.dueCount > 0 ? `Bắt đầu ôn tập (${startCount})` : `Học câu mới (${startCount})`}</LinkButton>
          : <LinkButton to="/questions" size="lg">Xem bộ câu hỏi</LinkButton>}
      </div>

      <div className="mb-8 grid grid-cols-[minmax(0,1fr)] gap-6 lg:grid-cols-[minmax(0,1fr)_520px]">
        <Card className="flex flex-col items-start gap-4 p-6">
          <span className="text-caption-bold text-tertiary-font">TIẾP TỤC ĐỌC</span>
          {cr ? (
            <>
              <div className="flex w-full flex-col gap-2">
                <h2 className="text-section-header text-default-font">{cr.article.title}</h2>
                <p className="line-clamp-3 text-body text-subtext-color">{cr.article.summary}</p>
              </div>
              <div className="flex w-full flex-wrap items-center gap-3">
                <LevelBadge level={cr.article.level as LevelSlug} />
                <span className="text-caption text-subtext-color">{topicName(cr.article.topic)} · {cr.article.readTimeMin} phút đọc · đã đọc {cr.percent}%</span>
              </div>
              <ProgressBar value={cr.percent} label="Tiến độ đọc bài" />
              <LinkButton to={`/articles/${cr.article.slug}`}>Đọc tiếp</LinkButton>
            </>
          ) : (
            <>
              <p className="text-body text-subtext-color">Bạn chưa có bài nào đang đọc dở. Chọn một bài để bắt đầu.</p>
              <LinkButton to="/articles">Xem bài viết</LinkButton>
            </>)}
        </Card>

        <Card className="flex flex-col gap-3 p-6">
          <div className="flex items-center justify-between">
            <span className="text-caption-bold text-tertiary-font">HÀNG ĐỢI ÔN TẬP HÔM NAY</span>
            {d.queueSize > 0 && <span className="text-caption-bold text-brand-700">{d.queueSize} thẻ · ~{d.queueMinutes} phút</span>}
          </div>
          {d.queue.length === 0
            ? <p className="py-6 text-center text-body text-tertiary-font">Không có thẻ nào đến hạn. Đọc thêm bài hoặc làm trắc nghiệm nhé.</p>
            : d.queue.map((q) => <QuestionBarRow key={q.id} q={q} />)}
          {d.queueSize > d.queue.length && <Link to="/review" className="text-body-bold text-brand-700 hover:underline">Xem toàn bộ {d.queueSize} thẻ →</Link>}
        </Card>
      </div>

      <div className="mb-8"><TopicRings topics={d.topics} /></div>
      <WeaknessMap rows={d.weakness} />
    </>
  );
}

export default function Dashboard() {
  const { user, can, permsReady } = useAuth();
  const [prefs] = usePrefs();
  const q = useDashboard();
  // Vai trò không có "Xem trang chủ cá nhân" thì thấy trang chủ như khách.
  if (!user || (permsReady && !can(P.DASHBOARD_VIEW))) return <GuestDashboard />;
  return (
    <>
      {!prefs.onboarded && (
        <Card className="mb-6 flex flex-wrap items-center justify-between gap-3 p-4">
          <span className="text-body text-default-font">Chọn trình độ và chủ đề ưu tiên để gợi ý đúng hơn.</span>
          <LinkButton to="/onboarding" size="sm" variant="primary">Thiết lập</LinkButton>
        </Card>
      )}
      <Async q={q} rows={4}>{(d) => <UserDashboard d={d} name={callName(user.displayName)} />}</Async>
    </>
  );
}
