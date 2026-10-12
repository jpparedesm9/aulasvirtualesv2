'use client';
import { MessageSquare, Pin } from 'lucide-react';
import Link from 'next/link';
import { useLocale, useTranslations } from 'next-intl';
import { Badge } from '@/components/ui';
import type { TopicSummary } from '@/lib/community/types';
import { cn } from '@/lib/utils/cn';

const UNITS: [Intl.RelativeTimeFormatUnit, number][] = [['day', 86_400], ['hour', 3_600], ['minute', 60]];

/** «hace 5 minutos» / «ahora» en el idioma activo. */
function relativeTime(iso: string, locale: string): string {
  const seconds = Math.round((new Date(iso).getTime() - Date.now()) / 1000);
  const rtf = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' });
  for (const [unit, size] of UNITS) if (Math.abs(seconds) >= size) return rtf.format(Math.trunc(seconds / size), unit);
  return rtf.format(0, 'second');
}

export function TopicCard({ courseId, topic }: { courseId: string; topic: TopicSummary }) {
  const t = useTranslations('community');
  const locale = useLocale();
  const placeholder = topic.title === null && topic.hidden;
  const title = topic.title ?? t('moderation.hiddenTitle');
  const excerpt = topic.excerpt ?? (topic.hidden ? t('wall.moderatedExcerpt') : null);
  const reactions = topic.reactions.LIKE + topic.reactions.HELPED + topic.reactions.CELEBRATE;
  return (
    <li className={cn('grid gap-3 rounded-xl border border-border-subtle bg-bg-surface p-6 transition-colors duration-150 hover:border-border-default', topic.unread && 'border-s-4 border-s-accent')}>
      <div className="flex items-start gap-4">
        {topic.pinned ? <><Pin className="mt-1 size-icon shrink-0 text-fg-link" aria-hidden strokeWidth={1.75} /><span className="sr-only">{t('wall.pinned')}</span></> : null}
        <Link href={`/courses/${encodeURIComponent(courseId)}/community/${encodeURIComponent(topic.id)}`}
          className={cn('min-w-0 flex-1 break-words text-base text-fg-primary hover:underline focus-visible:focus-ring', topic.unread ? 'font-bold' : 'font-medium', placeholder && 'italic text-fg-muted')}>
          {title}
        </Link>
        {topic.unread ? <><span aria-hidden className="mt-2 size-3 shrink-0 rounded-full bg-accent" /><span className="sr-only">{t('wall.unread')}</span></> : null}
      </div>
      {excerpt ? <p className="line-clamp-2 break-words text-sm text-fg-muted">{excerpt}</p> : null}
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-xs text-fg-muted">
        <Badge size="sm">{t(`categories.${topic.category}`)}</Badge>
        {topic.closed ? <Badge size="sm" tone="warning">{t('wall.closed')}</Badge> : null}
        <span>{t('wall.by', { name: topic.author?.name ?? t('author.deleted') })}</span>
        <span className="inline-flex items-center gap-2"><MessageSquare className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.replies', { count: topic.replyCount })}</span>
        {reactions > 0 ? <span>{t('wall.reactionsTotal', { count: reactions })}</span> : null}
        <span>{t('wall.lastActivity', { when: relativeTime(topic.lastActivityAt, locale) })}</span>
      </div>
    </li>
  );
}
