import { Link } from 'react-router-dom';
import { useAuth } from '../auth/AuthContext';
import { useBookmarks, useToggleBookmark } from '../lib/hooks';
import { topicName } from '../lib/labels';
import { Async, Card, EmptyState, LevelBadge, LinkButton, PageHeader } from '../components/ui';
import { IconBook, IconHelp, IconBookmark } from '../components/icons';
import { InlineText } from '../components/InlineText';

export default function Saved() {
  const { user } = useAuth();
  const b = useBookmarks();
  const toggle = useToggleBookmark();
  if (!user) return <><PageHeader title="Đã lưu" /><EmptyState title="Đăng nhập để xem mục đã lưu" action={<LinkButton to="/login" variant="primary">Đăng nhập</LinkButton>} /></>;
  return (
    <>
      <PageHeader title="Đã lưu" subtitle="Bài viết và câu hỏi bạn đánh dấu." />
      <Async q={b} rows={3} empty={(d) => d.length === 0 ? (
        <EmptyState title="Chưa lưu mục nào" hint="Bấm biểu tượng đánh dấu ở bài viết hoặc câu hỏi để lưu lại."
          action={<LinkButton to="/articles" variant="primary">Khám phá bài viết</LinkButton>} />) : null}>
        {(items) => (
          <div className="flex flex-col gap-3">
            {items.map((it) => {
              const to = it.type === 'article' ? `/articles/${it.slug ?? ''}` : `/questions/${it.id}`;
              return (
                <Card key={`${it.type}-${it.id}`} className="flex items-center gap-3 p-4">
                  {it.type === 'article' ? <IconBook className="shrink-0 text-brand-600" /> : <IconHelp className="shrink-0 text-brand-600" />}
                  <Link to={to} className="min-w-0 flex-1">
                    <div className="truncate text-body-bold text-default-font"><InlineText text={it.title} /></div>
                    <div className="mt-1 flex items-center gap-2 text-caption text-tertiary-font">
                      <span>{it.type === 'article' ? 'Bài viết' : 'Câu hỏi'}</span><LevelBadge level={it.level} /><span>{topicName(it.topic)}</span>
                    </div>
                  </Link>
                  <button aria-label="Bỏ lưu" disabled={toggle.isPending} onClick={() => toggle.mutate({ type: it.type, id: it.id, on: false })}
                    className="rounded-md p-2 text-brand-600 hover:bg-neutral-100"><IconBookmark fill="currentColor" /></button>
                </Card>);
            })}
          </div>)}
      </Async>
    </>
  );
}
