'use client';
import { CheckCircle2, MessageSquare, Pin } from 'lucide-react';
import Link from 'next/link';
import { useLocale, useTranslations } from 'next-intl';
import { Badge } from '@/components/ui';
import { communityBase } from '@/lib/community/constants';
import type { TopicSummary } from '@/lib/community/types';
import { cn } from '@/lib/utils/cn';
import { relativeTime } from '@/lib/utils/datetime';

/** `basePath`: dónde viven los temas (el muro por defecto; una actividad pasa la suya para que los enlaces no salgan de ella). */
export function TopicCard({ courseId, topic, basePath = communityBase(courseId), hideCategory = false }: { courseId: string; topic: TopicSummary; basePath?: string; hideCategory?: boolean }) {
  const t = useTranslations('community');
  const locale = useLocale();
  const placeholder = topic.title === null;
  // Como en la vista del tema: «oculto» si lo retiró la moderación; si no (raíz eliminada), «sin título visible».
  const title = topic.title ?? t(topic.hidden ? 'moderation.hiddenTitle' : 'topic.untitled');
  const excerpt = topic.excerpt ?? (topic.hidden ? t('wall.moderatedExcerpt') : null);
  const reactions = topic.reactions.LIKE + topic.reactions.HELPED + topic.reactions.CELEBRATE;
  return (
    <li className={cn('grid gap-3 rounded-xl border border-border-subtle bg-bg-surface p-6 transition-colors duration-150 hover:border-border-default', topic.unread && 'border-s-4 border-s-accent')}>
      <div className="flex items-start gap-4">
        {topic.pinned ? <><Pin className="mt-1 size-icon shrink-0 text-fg-link" aria-hidden strokeWidth={1.75} /><span className="sr-only">{t('wall.pinned')}</span></> : null}
        <Link href={`${basePath}/${encodeURIComponent(topic.id)}`}
          className={cn('min-w-0 flex-1 break-words text-base text-fg-primary hover:underline focus-visible:focus-ring', topic.unread ? 'font-bold' : 'font-medium', placeholder && 'italic text-fg-muted')}>
          {title}
        </Link>
        {topic.unread ? <><span aria-hidden className="mt-2 size-3 shrink-0 rounded-full bg-accent" /><span className="sr-only">{t('wall.unread')}</span></> : null}
      </div>
      {excerpt ? <p className="line-clamp-2 break-words text-sm text-fg-muted">{excerpt}</p> : null}
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-xs text-fg-muted">
        {hideCategory ? null : <Badge size="sm">{t(`categories.${topic.category}`)}</Badge>}
        {topic.closed ? <Badge size="sm" tone="warning">{t('wall.closed')}</Badge> : null}
        {topic.resolved ? <Badge size="sm" tone="success"><CheckCircle2 className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.resolved')}</Badge> : null}
        <span>{t('wall.by', { name: topic.author?.name ?? t('author.deleted') })}</span>
        <span className="inline-flex items-center gap-2"><MessageSquare className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.replies', { count: topic.replyCount })}</span>
        {reactions > 0 ? <span>{t('wall.reactionsTotal', { count: reactions })}</span> : null}
        <span>{t('wall.lastActivity', { when: relativeTime(topic.lastActivityAt, locale) })}</span>
      </div>
    </li>
  );
}
