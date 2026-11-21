import { Link } from 'react-router-dom';
import { useTopicOptions, useTopics } from '../lib/hooks';
import { loadBest } from '../lib/quiz';
import { Card, PageHeader, Skeleton } from '../components/ui';
import { IconCheck } from '../components/icons';

/** Trang tổng hợp trắc nghiệm: chủ đề đã có bộ câu hỏi lên trước, chủ đề chưa có hiện mờ "Sắp có". */
export default function QuizHub() {
  const topics = useTopics();
  const options = useTopicOptions();
  const count = new Map((topics.data ?? []).map((t) => [t.slug, t.quizCount ?? 0]));
  const ready = options.filter((t) => (count.get(t.slug) ?? 0) > 0);
  const soon = options.filter((t) => (count.get(t.slug) ?? 0) === 0);

  return (
    <>
      <PageHeader title="Trắc nghiệm theo chủ đề" subtitle="Chọn 1 hoặc nhiều đáp án đúng, chấm ngay và có giải thích sau mỗi câu." />

      {topics.isLoading && <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">{[0, 1, 2].map((i) => <Skeleton key={i} className="h-28 w-full" />)}</div>}

      {!topics.isLoading && ready.length === 0 && <p className="text-body text-tertiary-font">Chưa có chủ đề nào có câu trắc nghiệm.</p>}

      {ready.length > 0 && (
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {ready.map((t) => {
            const best = loadBest(t.slug);
            return (
              <Link key={t.slug} to={`/topics/${t.slug}/quiz`}>
                <Card className="h-full p-4 transition-shadow hover:shadow-md">
                  <div className="flex items-center gap-2 text-body-bold text-default-font"><IconCheck size={16} className="text-brand-600" />{t.name}</div>
                  <p className="mt-1 line-clamp-2 text-caption text-subtext-color">{t.blurb}</p>
                  <div className="mt-3 text-caption text-tertiary-font">
                    {count.get(t.slug)} câu{best && <> · điểm cao nhất {best.percent}%</>}
                  </div>
                </Card>
              </Link>);
          })}
        </div>)}

      {soon.length > 0 && !topics.isLoading && (
        <section className="mt-8" aria-labelledby="soon">
          <h2 id="soon" className="mb-3 text-subheader text-subtext-color">Sắp có</h2>
          <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
            {soon.map((t) => (
              <Card key={t.slug} className="p-4 opacity-60">
                <div className="text-body-bold text-default-font">{t.name}</div>
                <p className="mt-1 line-clamp-2 text-caption text-subtext-color">{t.blurb}</p>
              </Card>))}
          </div>
        </section>)}
    </>
  );
}
