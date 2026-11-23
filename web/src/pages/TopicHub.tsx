import type { ReactNode } from 'react';
import { Link, useParams } from 'react-router-dom';
import { ApiError } from '../api/client';
import type { TopicHubData } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { useTopicHub, useTopicOptions } from '../lib/hooks';
import { formatMinutes } from '../lib/labels';
import { ArticleCard, QuestionBarRow } from '../components/Cards';
import { Card, ErrorState, LinkButton, ProgressRing, Skeleton } from '../components/ui';
import { IconBook, IconCheck, IconHelp } from '../components/icons';
import NotFound from './NotFound';
import { P } from '../lib/permissions';

function Stat({ value, label }: { value: ReactNode; label: string }) {
  return <div className="flex flex-col items-start">
    <span className="text-header text-default-font">{value}</span>
    <span className="text-caption text-subtext-color">{label}</span>
  </div>;
}

function BigCard({ icon, tone, title, text, stats, action }: {
  icon: ReactNode; tone: string; title: string; text: string; stats: ReactNode; action: ReactNode;
}) {
  return (
    <Card className="flex flex-col items-start gap-5 p-8">
      <div className={`flex h-12 w-12 flex-none items-center justify-center rounded-lg ${tone}`}>{icon}</div>
      <div className="flex flex-col gap-2">
        <h2 className="text-section-header text-default-font">{title}</h2>
        <p className="text-body text-subtext-color">{text}</p>
      </div>
      <div className="flex flex-wrap items-center gap-6">{stats}</div>
      {action}
    </Card>
  );
}

function HubBody({ d, blurb }: { d: TopicHubData; blurb: string }) {
  const { user: me, can } = useAuth();
  const u = d.user;
  return (
    <>
      <div className="mb-8 flex items-center justify-between gap-4">
        <div className="min-w-0">
          <nav aria-label="Vị trí" className="text-caption text-subtext-color">
            <Link to={me ? '/progress' : '/'} className="hover:underline">Chủ đề</Link> / {d.name}
          </nav>
          <h1 className="text-heading-1 text-default-font mobile:text-header">{d.name}</h1>
          {blurb && <p className="mt-1 text-body text-subtext-color">{blurb}</p>}
        </div>
        {u && <ProgressRing value={u.progressPercent} size={72} label={`Tiến độ đọc ${d.name}`} />}
      </div>

      <div className="mb-8 grid grid-cols-[minmax(0,1fr)] gap-6 md:grid-cols-2">
        <BigCard tone="bg-brand-50 text-brand-700" icon={<IconBook size={24} />}
          title="Bài viết chuyên sâu"
          text="Đọc để hiểu bản chất: cơ chế bên trong, trade-off và cách trả lời ở mức Senior."
          stats={<>
            <Stat value={d.articleCount} label="bài viết" />
            {u && <Stat value={`${u.articlesRead}/${d.articleCount}`} label="đã đọc" />}
            <Stat value={d.totalReadMinutes ? `~${formatMinutes(d.totalReadMinutes)}` : '—'} label="tổng thời gian" />
          </>}
          action={<LinkButton to={`/articles?topic=${d.slug}`} variant="primary">Xem bài viết</LinkButton>} />

        {u && can(P.QUESTIONS_VIEW) ? (
          <BigCard tone="bg-success-100 text-success-800" icon={<IconHelp size={24} />}
            title="Bộ câu hỏi phỏng vấn"
            text="Luyện trả lời: ẩn đáp án, tự chấm và lặp lại ngắt quãng."
            stats={<>
              <Stat value={d.questionCount} label="câu hỏi" />
              <Stat value={u.mastered} label="thành thạo" />
              <Stat value={u.dueToday} label="cần ôn hôm nay" />
            </>}
            action={<div className="flex flex-wrap gap-2">
              <LinkButton to={`/questions?topic=${d.slug}`}>Luyện câu hỏi</LinkButton>
              {u.dueToday > 0 && can(P.REVIEW_RUN) && <LinkButton to={`/review?topic=${d.slug}`} variant="primary">Ôn {u.dueToday} thẻ đến hạn</LinkButton>}
            </div>} />
        ) : (
          <BigCard tone="bg-success-100 text-success-800" icon={<IconCheck size={24} />}
            title="Trắc nghiệm"
            text="Chọn 1 hoặc nhiều đáp án đúng, chấm ngay và có giải thích sau mỗi câu."
            stats={<Stat value={d.quizCount} label="câu trắc nghiệm" />}
            action={d.quizCount > 0
              ? <LinkButton to={`/topics/${d.slug}/quiz`} variant="primary">Làm trắc nghiệm</LinkButton>
              : <span className="text-body text-tertiary-font">Sắp có</span>} />
        )}
      </div>

      {u && can(P.QUESTIONS_VIEW) && d.quizCount > 0 && (
        <Card className="mb-8 flex flex-wrap items-center justify-between gap-4 p-5">
          <div>
            <div className="text-subheader text-default-font">Trắc nghiệm</div>
            <div className="text-body text-subtext-color">{d.quizCount} câu · chọn 1 hoặc nhiều đáp án đúng · có giải thích sau mỗi câu</div>
          </div>
          <LinkButton to={`/topics/${d.slug}/quiz`}><IconCheck size={16} />Làm trắc nghiệm</LinkButton>
        </Card>)}

      {!u && (
        <Card className="mb-8 flex flex-wrap items-center justify-between gap-3 p-5">
          <span className="text-body text-default-font">Đăng nhập để luyện bộ câu hỏi phỏng vấn, theo dõi tiến độ đọc và nhận lịch ôn.</span>
          <div className="flex gap-2"><LinkButton to="/register" variant="primary" size="sm">Tạo tài khoản</LinkButton><LinkButton to="/login" size="sm">Đăng nhập</LinkButton></div>
        </Card>)}

      <div className="grid grid-cols-[minmax(0,1fr)] gap-6 md:grid-cols-2">
        <section aria-labelledby="next">
          <h2 id="next" className="mb-3 text-subheader text-default-font">{u ? 'Bài viết nên đọc tiếp' : 'Bắt đầu từ bài này'}</h2>
          {d.nextArticle
            ? <ArticleCard a={d.nextArticle} />
            : <p className="text-body text-tertiary-font">{u ? 'Bạn đã đọc hết bài viết của chủ đề này.' : 'Chưa có bài viết cho chủ đề này.'}</p>}
        </section>
        {u && (
          <section aria-labelledby="freq">
            <h2 id="freq" className="mb-3 text-subheader text-default-font">Câu hỏi hay gặp</h2>
            {d.frequentQuestions.length === 0
              ? <p className="text-body text-tertiary-font">Chưa có câu hỏi cho chủ đề này.</p>
              : <div className="flex flex-col gap-3">{d.frequentQuestions.map((q) => <QuestionBarRow key={q.id} q={q} />)}</div>}
          </section>)}
      </div>
    </>
  );
}

export default function TopicHub() {
  const { slug = '' } = useParams();
  const q = useTopicHub(slug);
  const blurb = useTopicOptions().find((t) => t.slug === slug)?.blurb ?? '';
  if (q.isLoading) return <div className="space-y-4"><Skeleton className="h-10 w-64" /><Skeleton className="h-64 w-full" /></div>;
  if (q.isError) return q.error instanceof ApiError && q.error.status === 404 ? <NotFound what="chủ đề" /> : <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  if (!q.data) return null;
  return <HubBody d={q.data} blurb={blurb} />;
}
