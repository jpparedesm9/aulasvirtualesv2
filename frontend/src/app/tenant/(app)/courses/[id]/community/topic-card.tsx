'use client';
import { CheckCircle2, MessageCircle, Pin, ThumbsUp } from 'lucide-react';
import Link from 'next/link';
import { useLocale, useTranslations } from 'next-intl';
import { Avatar, Badge } from '@/components/ui';
import { communityBase } from '@/lib/community/constants';
import type { TopicSummary } from '@/lib/community/types';
import { cn } from '@/lib/utils/cn';
import { relativeTime } from '@/lib/utils/datetime';

/**
 * `basePath`: dónde viven los temas (el muro por defecto; una actividad pasa la suya para que los enlaces no salgan de ella).
 * Con `onOpen`, un clic normal en el título o en la tarjeta abre el tema en un diálogo; el enlace conserva su dirección (abrir en otra
 * pestaña, copiar, teclado con Ctrl) y lleva a la página completa del tema.
 */
export function TopicCard({ courseId, topic, basePath = communityBase(courseId), hideCategory = false, onOpen }: { courseId: string; topic: TopicSummary; basePath?: string; hideCategory?: boolean; onOpen?: (topicId: string) => void }) {
  const t = useTranslations('community');
  const locale = useLocale();
  const placeholder = topic.title === null;
  // Como en la vista del tema: «oculto» si lo retiró la moderación; si no (raíz eliminada), «sin título visible».
  const title = topic.title ?? t(topic.hidden ? 'moderation.hiddenTitle' : 'topic.untitled');
  const excerpt = topic.excerpt ?? (topic.hidden ? t('wall.moderatedExcerpt') : null);
  const reactions = topic.reactions.LIKE + topic.reactions.HELPED + topic.reactions.CELEBRATE;
  const author = topic.author?.name ?? t('author.deleted');
  return (
    <li onClick={onOpen ? (e) => { if (!(e.target as HTMLElement).closest('a,button')) onOpen(topic.id); } : undefined}
      className={cn('grid gap-4 rounded-xl border border-border-subtle bg-bg-surface p-6 transition-colors duration-150 hover:border-border-default', onOpen && 'cursor-pointer', topic.unread && 'border-s-4 border-s-accent')}>
      <div className="flex items-center gap-4">
        <Avatar name={author} size="md" />
        <div className="grid min-w-0 flex-1">
          <span className="truncate text-sm font-semibold text-fg-primary">{author}</span>
          <span className="flex flex-wrap items-center gap-x-3 text-xs text-fg-muted">
            <span>{relativeTime(topic.createdAt, locale)}</span>
            {hideCategory ? null : <><span aria-hidden>•</span><span>{t(`categories.${topic.category}`)}</span></>}
          </span>
        </div>
        {topic.pinned ? <><Pin className="size-icon shrink-0 text-fg-link" aria-hidden strokeWidth={1.75} /><span className="sr-only">{t('wall.pinned')}</span></> : null}
        {topic.unread ? <><span aria-hidden className="size-3 shrink-0 rounded-full bg-accent" /><span className="sr-only">{t('wall.unread')}</span></> : null}
      </div>
      <Link href={`${basePath}/${encodeURIComponent(topic.id)}`}
        onClick={onOpen ? (e) => { if (e.button === 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey) { e.preventDefault(); onOpen(topic.id); } } : undefined}
        className={cn('min-w-0 break-words text-lg text-fg-primary hover:underline focus-visible:focus-ring', topic.unread ? 'font-bold' : 'font-semibold', placeholder && 'italic text-fg-muted')}>
        {title}
      </Link>
      {excerpt ? <p className="line-clamp-2 break-words text-sm text-fg-muted">{excerpt}</p> : null}
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-sm text-fg-muted">
        <span className="inline-flex items-center gap-2"><ThumbsUp className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.reactionsTotal', { count: reactions })}</span>
        <span className="inline-flex items-center gap-2"><MessageCircle className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.replies', { count: topic.replyCount })}</span>
        {topic.closed ? <Badge size="sm" tone="warning">{t('wall.closed')}</Badge> : null}
        {topic.resolved ? <Badge size="sm" tone="success"><CheckCircle2 className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.resolved')}</Badge> : null}
      </div>
    </li>
  );
}
