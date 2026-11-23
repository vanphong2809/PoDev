import { Link } from 'react-router-dom';
import type { ArticleSummary, LevelSlug, QuestionSummary } from '../api/types';
import { formatSeconds, topicName } from '../lib/labels';
import { useAuth } from '../auth/AuthContext';
import { useToggleBookmark } from '../lib/hooks';
import { Card, LevelBadge, MasteryBadge, Tag, cx } from './ui';
import { IconBookmark, IconCheck, IconChevronRight, IconClock, IconFlame } from './icons';
import { InlineText } from './InlineText';
import { P } from '../lib/permissions';

export function BookmarkButton({ type, id, on, className }: { type: 'article' | 'question'; id: string; on: boolean; className?: string }) {
  const { user, can } = useAuth();
  const m = useToggleBookmark();
  if (!user || !can(type === 'question' ? P.QUESTIONS_SAVE : P.ARTICLES_SAVE)) return null;
  return (
    <button type="button" aria-pressed={on} aria-label={on ? 'Bỏ lưu' : 'Lưu lại'} disabled={m.isPending}
      onClick={(e) => { e.preventDefault(); e.stopPropagation(); m.mutate({ type, id, on: !on }); }}
      className={cx('rounded-md p-1.5 hover:bg-neutral-100', on ? 'text-brand-600' : 'text-tertiary-font', className)}>
      <IconBookmark size={16} fill={on ? 'currentColor' : 'none'} />
    </button>
  );
}

/** ArticleCard (thiết kế): rounded-xl, p-5, gap-3, tiêu đề section-header, hover đổ bóng + viền đậm hơn. */
export function ArticleCard({ a }: { a: ArticleSummary }) {
  return (
    <Link to={`/articles/${a.slug}`}
      className="flex h-full w-full flex-col items-start gap-3 rounded-xl border border-solid border-neutral-border bg-surface-card p-5 hover:border-neutral-300 hover:shadow-md">
      <div className="flex w-full items-center justify-between">
        <span className="text-caption-bold text-brand-700">{topicName(a.topic)} · {a.subtopic}</span>
        <BookmarkButton type="article" id={a.id} on={!!a.state?.bookmarked} className="-m-1.5 !text-subtext-color" />
      </div>
      <div className="flex w-full flex-col items-start gap-1.5">
        <span className="w-full text-section-header text-default-font"><InlineText text={a.title} /></span>
        <span className="line-clamp-2 w-full text-body text-subtext-color">{a.summary}</span>
      </div>
      <div className="mt-auto flex w-full flex-wrap items-center gap-3">
        <LevelBadge level={a.level} />
        <span className="flex items-center gap-1 text-caption text-subtext-color"><IconClock size={14} />{a.readTimeMin} phút đọc</span>
        {a.state?.read && <span className="flex items-center gap-1 text-caption text-subtext-color"><IconCheck size={14} />Đã đọc</span>}
      </div>
    </Link>
  );
}

export function QuestionRow({ q }: { q: QuestionSummary }) {
  return (
    <Card className="transition-shadow hover:shadow-md">
      <Link to={`/questions/${q.id}`} className="flex items-start gap-3 p-4">
        <div className="min-w-0 flex-1">
          <div className="mb-1.5 flex flex-wrap items-center gap-2">
            <LevelBadge level={q.level} />
            {q.frequent && <span className="inline-flex items-center gap-1 text-caption text-subtext-color"><IconFlame size={14} />Hay hỏi</span>}
            {q.state && q.state.mastery !== 'NEW' && <MasteryBadge mastery={q.state.mastery} />}
            <span className="text-caption text-tertiary-font">{topicName(q.topic)} · {q.subtopic}</span>
          </div>
          <h3 className="text-body-bold text-default-font"><InlineText text={q.title} /></h3>
          <div className="mt-2 flex flex-wrap items-center gap-2">
            {q.tags.slice(0, 3).map((t) => <Tag key={t}>{t}</Tag>)}
            <span className="inline-flex items-center gap-1 text-caption text-tertiary-font"><IconClock size={14} />{formatSeconds(q.estimatedSeconds)}</span>
          </div>
        </div>
        <BookmarkButton type="question" id={q.id} on={!!q.state?.bookmarked} />
      </Link>
    </Card>
  );
}

/** QuestionRow (thiết kế): vạch cấp độ h-10 w-1 dạng viên thuốc, tiêu đề + chủ đề/"Hay gặp", trạng thái, mũi tên. */
const LEVEL_BAR: Record<LevelSlug, string> = {
  basic: 'bg-success-600', intermediate: 'bg-info-600', advanced: 'bg-warning-600', expert: 'bg-error-600',
};
export function QuestionBarRow({ q, showStatus }: { q: QuestionSummary; showStatus?: boolean }) {
  return (
    <Link to={`/questions/${q.id}`}
      className="flex w-full items-center gap-4 rounded-lg border border-solid border-neutral-border bg-default-background px-4 py-3 hover:bg-subtle-background">
      <span aria-hidden className={cx('h-10 w-1 flex-none rounded-full', LEVEL_BAR[q.level])} />
      <div className="flex min-w-0 grow shrink-0 basis-0 flex-col items-start gap-1">
        <span className="w-full text-body-bold text-default-font"><InlineText text={q.title} /></span>
        <div className="flex w-full items-center gap-2">
          <span className="text-caption text-subtext-color">{topicName(q.topic)}{showStatus && ` · ${q.subtopic}`}</span>
          {q.frequent && <span className="flex h-5 items-center rounded-sm bg-brand-50 px-1.5 text-caption-bold text-brand-700">Hay gặp</span>}
        </div>
      </div>
      {showStatus && <div className="flex items-center"><MasteryBadge mastery={q.state?.mastery ?? 'NEW'} /></div>}
      <IconChevronRight size={16} className="flex-none text-subtext-color" />
    </Link>
  );
}
