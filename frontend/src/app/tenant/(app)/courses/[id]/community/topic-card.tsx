'use client';
import { CheckCircle2, MessageCircle, Pin, ThumbsUp } from 'lucide-react';
import { AppLink } from '@/components/ui/app-link';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { Avatar, AvatarGroup, Badge } from '@/components/ui';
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
  // La miniatura es un GET prefirmado de 10 min: si caduca en una lista guardada en caché, se retira en vez de pintarse rota.
  const [brokenThumb, setBrokenThumb] = useState(false);
  // Con el ahorro de datos la miniatura decorativa no se pinta (valor en vivo).
  const { active: saver } = useDataSaver();
  return (
    <li onClick={onOpen ? (e) => { if (!(e.target as HTMLElement).closest('a,button')) onOpen(topic.id); } : undefined}
      className={cn('grid gap-4 rounded-xl border border-border-subtle bg-bg-surface p-6 transition-colors duration-150 hover:border-border-default', onOpen && 'cursor-pointer',
        topic.pinned && 'border-status-warning hover:border-status-warning', topic.unread && 'border-s-4 border-s-accent')}>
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
      <div className="flex items-start gap-5">
        <div className="grid min-w-0 flex-1 gap-4">
          <AppLink href={`${basePath}/${encodeURIComponent(topic.id)}`}
            onClick={onOpen ? (e) => { if (e.button === 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey) { e.preventDefault(); onOpen(topic.id); } } : undefined}
            className={cn('min-w-0 break-words text-lg text-fg-primary hover:underline focus-visible:focus-ring', topic.unread ? 'font-bold' : 'font-semibold', placeholder && 'italic text-fg-muted')}>
            {title}
          </AppLink>
          {excerpt ? <p className="line-clamp-2 break-words text-sm text-fg-muted">{excerpt}</p> : null}
        </div>
        {/* Decorativa: la primera imagen del mensaje raíz (el título y el extracto ya dicen de qué va). */}
        {topic.thumbnail && !brokenThumb && !saver ? <img src={topic.thumbnail} alt="" loading="lazy" onError={() => setBrokenThumb(true)} className="size-20 shrink-0 rounded-lg border border-border-subtle object-cover" /> : null}
      </div>
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-sm text-fg-muted">
        <span className="inline-flex items-center gap-2"><ThumbsUp className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.reactionsTotal', { count: reactions })}</span>
        <span className="inline-flex items-center gap-2"><MessageCircle className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.replies', { count: topic.replyCount })}</span>
        {topic.closed ? <Badge size="sm" tone="warning">{t('wall.closed')}</Badge> : null}
        {topic.resolved ? <Badge size="sm" tone="success"><CheckCircle2 className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.resolved')}</Badge> : null}
        {topic.replyCount > 0 || topic.participants.length > 0 ? (
          <span className="ms-auto inline-flex items-center gap-3">
            {topic.participants.length > 0 ? <AvatarGroup items={topic.participants.map((p) => ({ name: p.name, seed: p.id }))} max={3} size="sm" /> : null}
            {topic.replyCount > 0 ? <span>{t('wall.lastComment', { when: relativeTime(topic.lastActivityAt, locale) })}</span> : null}
          </span>
        ) : null}
      </div>
    </li>
  );
}
