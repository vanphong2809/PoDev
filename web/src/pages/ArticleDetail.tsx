import { useEffect, useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import { useArticle } from '../lib/hooks';
import { useAuth } from '../auth/AuthContext';
import { parseDoc } from '../lib/markdown';
import { levelName, topicName } from '../lib/labels';
import { Markdown } from '../components/Markdown';
import { ArticleCard, BookmarkButton, QuestionRow } from '../components/Cards';
import { Button, Card, ErrorState, LevelBadge, Skeleton, Tag, cx } from '../components/ui';
import { IconCheck, IconChevronLeft, IconClock, IconList } from '../components/icons';
import { ApiError } from '../api/client';
import NotFound from './NotFound';
import { InlineText } from '../components/InlineText';
import { ArticleChat } from '../components/ArticleChat';
import { P } from '../lib/permissions';

function Toc({ items, active, onPick }: { items: { id: string; text: string; level: number }[]; active: string; onPick?: () => void }) {
  return (
    <nav aria-label="Mục lục" className="flex flex-col gap-0.5 text-body">
      {items.map((t) => (
        <a key={t.id} href={`#${t.id}`} onClick={onPick}
          className={cx('rounded-md py-1 pr-2 transition-colors', t.level === 3 ? 'pl-6 text-caption' : 'pl-3',
            active === t.id ? 'bg-brand-50 font-semibold text-brand-700' : 'text-subtext-color hover:text-default-font')}>
          {t.text}
        </a>
      ))}
    </nav>
  );
}

export default function ArticleDetail() {
  const { slug = '' } = useParams();
  const { user: signedIn, can } = useAuth();
  // Lưu tiến độ đọc và đánh dấu đã đọc cần quyền articles.track; thiếu quyền thì đọc như khách.
  const user = signedIn && can(P.ARTICLES_TRACK) ? signedIn : null;
  const qc = useQueryClient();
  const q = useArticle(slug);
  const [tocOpen, setTocOpen] = useState(false);
  const [active, setActive] = useState('');
  const [progress, setProgress] = useState(0);
  const endRef = useRef<HTMLDivElement>(null);
  const autoMarked = useRef<string | null>(null);

  const markRead = useMutation({
    mutationFn: () => api.markRead(slug),
    onSuccess: () => { for (const k of ['article', 'articles', 'progress', 'dashboard']) qc.invalidateQueries({ queryKey: [k] }); },
  });

  const a = q.data;
  const doc = a ? parseDoc(a.bodyMd) : null;

  // Tiến độ đọc + mục đang xem
  useEffect(() => {
    const on = () => {
      const h = document.documentElement;
      const max = h.scrollHeight - h.clientHeight;
      setProgress(max > 0 ? Math.min(1, window.scrollY / max) : 0);
    };
    on();
    window.addEventListener('scroll', on, { passive: true });
    return () => window.removeEventListener('scroll', on);
  }, [a?.id]);

  useEffect(() => {
    if (!doc || doc.toc.length === 0) return;
    const els = doc.toc.map((t) => document.getElementById(t.id)).filter((e): e is HTMLElement => !!e);
    const io = new IntersectionObserver((entries) => {
      const vis = entries.filter((e) => e.isIntersecting).sort((x, y) => x.boundingClientRect.top - y.boundingClientRect.top)[0];
      if (vis) setActive(vis.target.id);
    }, { rootMargin: '-80px 0px -70% 0px' });
    els.forEach((e) => io.observe(e));
    return () => io.disconnect();
  }, [a?.id]); // eslint-disable-line react-hooks/exhaustive-deps

  // Lưu % đã đọc (cho "Tiếp tục đọc" ở trang chủ): gửi khi tăng, tối đa mỗi 5 giây, và khi rời trang.
  const sentPct = useRef(0);
  const latestPct = useRef(0);
  latestPct.current = Math.round(progress * 100);
  useEffect(() => {
    if (!user || !a || a.state?.read) return;
    sentPct.current = 0;
    const send = () => {
      const pct = latestPct.current;
      if (pct > sentPct.current && pct >= 1) {
        const first = sentPct.current === 0;
        sentPct.current = pct;
        api.saveArticleProgress(a.slug, pct)
          .then(() => { if (first) { qc.invalidateQueries({ queryKey: ['dashboard'] }); qc.invalidateQueries({ queryKey: ['progress'] }); } })
          .catch(() => { sentPct.current = 0; });
      }
    };
    const t = setInterval(send, 5000);
    return () => { clearInterval(t); send(); };
  }, [user, a?.slug, a?.state?.read]); // eslint-disable-line react-hooks/exhaustive-deps

  // Tự đánh dấu đã đọc khi kéo tới cuối bài (một lần mỗi bài)
  useEffect(() => {
    if (!user || !a || a.state?.read || !endRef.current) return;
    const io = new IntersectionObserver(([e]) => {
      if (e.isIntersecting && autoMarked.current !== a.slug) { autoMarked.current = a.slug; markRead.mutate(); }
    }, { threshold: 1 });
    io.observe(endRef.current);
    return () => io.disconnect();
  }, [user, a?.slug, a?.state?.read]); // eslint-disable-line react-hooks/exhaustive-deps

  if (q.isLoading) return <div className="mx-auto max-w-[900px] space-y-4"><Skeleton className="h-10 w-3/4" /><Skeleton className="h-6 w-full" /><Skeleton className="h-96 w-full" /></div>;
  if (q.isError) return q.error instanceof ApiError && q.error.status === 404 ? <NotFound what="bài viết" /> : <ErrorState error={q.error} onRetry={() => q.refetch()} />;
  if (!a || !doc) return null;

  return (
    <>
      <div className="fixed inset-x-0 top-0 z-30 h-0.5 md:left-64" aria-hidden>
        <div className="h-full bg-brand-600 transition-[width] duration-100" style={{ width: `${progress * 100}%` }} />
      </div>

      <Link to="/articles" className="mb-4 inline-flex items-center gap-1 text-body text-subtext-color hover:text-default-font"><IconChevronLeft size={16} />Tất cả bài viết</Link>

      <div className="grid gap-10 lg:grid-cols-[minmax(0,900px)_220px]">
        {/* min-w-0: không để khối code/sơ đồ rộng đẩy cột bài viết tràn ngang trên điện thoại. */}
        <article className="min-w-0">
          <header className="mb-8">
            <div className="mb-3 flex flex-wrap items-center gap-2">
              <LevelBadge level={a.level} />
              <Link to={`/articles?topic=${a.topic}`} className="text-caption text-tertiary-font hover:underline">{topicName(a.topic)} · {a.subtopic}</Link>
            </div>
            <div className="flex items-start justify-between gap-3">
              <h1 className="text-heading-1 text-default-font mobile:text-header"><InlineText text={a.title} /></h1>
              <BookmarkButton type="article" id={a.id} on={!!a.state?.bookmarked} />
            </div>
            <p className="mt-3 text-article-lead text-subtext-color mobile:text-subheader">{a.summary}</p>
            <div className="mt-4 flex flex-wrap items-center gap-3 text-caption text-tertiary-font">
              <span className="inline-flex items-center gap-1"><IconClock size={14} />{a.readTimeMin} phút đọc</span>
              <span>Cập nhật {new Date(a.updatedAt).toLocaleDateString('vi-VN')}</span>
              {a.tags.map((t) => <Tag key={t}>{t}</Tag>)}
            </div>
          </header>

          {/* Mục lục mobile */}
          {doc.toc.length > 0 && (
            <div className="mb-6 lg:hidden">
              <Button size="sm" onClick={() => setTocOpen((v) => !v)} aria-expanded={tocOpen}><IconList size={16} />Mục lục</Button>
              {tocOpen && <Card className="mt-2 p-3"><Toc items={doc.toc} active={active} onPick={() => setTocOpen(false)} /></Card>}
            </div>
          )}

          <Markdown source={a.bodyMd} />

          {a.keyTakeaways.length > 0 && (
            <Card className="mt-10 border-l-4 border-l-brand-500 p-6">
              <h2 className="mb-3 text-section-header text-default-font">Key takeaways</h2>
              <ul className="list-disc space-y-2 pl-5 text-[15px] leading-[26px] text-default-font">{a.keyTakeaways.map((k) => <li key={k}><InlineText text={k} /></li>)}</ul>
            </Card>
          )}

          <div ref={endRef} className="mt-8 flex items-center justify-between gap-3 border-t border-neutral-border pt-6">
            {user ? (a.state?.read
              ? <span className="inline-flex items-center gap-2 text-body-bold text-subtext-color"><IconCheck />Bạn đã đọc bài này</span>
              : <Button onClick={() => markRead.mutate()} loading={markRead.isPending}><IconCheck size={16} />Đánh dấu đã đọc</Button>)
              : !signedIn && <span className="text-body text-tertiary-font"><Link className="text-brand-700 underline" to="/login">Đăng nhập</Link> để lưu tiến độ đọc.</span>}
          </div>

          {a.relatedQuestions.length > 0 && can(P.QUESTIONS_VIEW) && (
            <section className="mt-12" aria-labelledby="rq">
              <h2 id="rq" className="mb-1 text-section-header text-default-font">Câu hỏi liên quan</h2>
              <p className="mb-4 text-body text-subtext-color">Kiểm tra xem bạn đã nắm bài chưa.</p>
              <div className="flex flex-col gap-3">{a.relatedQuestions.map((x) => <QuestionRow key={x.id} q={x} />)}</div>
              <Link to={`/questions?article=${a.slug}`} className="mt-3 inline-block text-body-bold text-brand-700 hover:underline">Xem tất cả →</Link>
            </section>
          )}

          {a.relatedArticles.length > 0 && (
            <section className="mt-12" aria-labelledby="ra">
              <h2 id="ra" className="mb-4 text-section-header text-default-font">Đọc tiếp</h2>
              <div className="grid gap-4 md:grid-cols-2">{a.relatedArticles.map((x) => <ArticleCard key={x.id} a={x} />)}</div>
            </section>
          )}
        </article>

        {/* Mục lục desktop */}
        <aside className="hidden lg:block">
          <div className="sticky top-24">
            <div className="mb-2 text-caption-bold uppercase tracking-wide text-tertiary-font">Mục lục</div>
            <Toc items={doc.toc} active={active} />
            <div className="mt-4 text-caption text-tertiary-font">Cấp độ: {levelName(a.level)}</div>
          </div>
        </aside>
      </div>

      {/* Hỏi đáp AI theo bài: chỉ có trong trang đọc bài; key theo bài để mỗi bài một hội thoại riêng. */}
      {signedIn && can(P.ARTICLES_AI_CHAT) && <ArticleChat key={a.slug} slug={a.slug} title={a.title} />}
    </>
  );
}
