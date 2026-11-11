'use client';
import { MessageSquarePlus, Play } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import dynamic from 'next/dynamic';
import { useEffect, useRef, useState } from 'react';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Alert, Button, EmptyState, LoadMore, Skeleton, useToast } from '@/components/ui';
import type { NativeVideoControl } from '@/components/ui/native-video';
import { useSpace, useTopics } from '@/lib/community/hooks';
import type { SpaceInfo, TopicSummary } from '@/lib/community/types';
import { useVideoSpace } from '@/lib/video-comments/hooks';
import { formatSecond } from '@/lib/video-comments/time';
import type { VideoSpace } from '@/lib/video-comments/types';
import { relativeTime } from '@/lib/utils/datetime';
import { CommentForm } from './comment-form';

/** El hilo (PostItem, respuestas, reacciones, caja de respuesta) se descarga solo al abrir un comentario. */
const CommentThread = dynamic(() => import('./comment-thread').then((m) => m.CommentThread), { loading: () => <Skeleton className="h-24" /> });

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

/** Un comentario: su minuto (siempre desde `videoSecond`, nunca desde el título, que un comentario oculto no trae), autor, fecha y extracto; el hilo se abre a demanda. */
function CommentItem({ courseId, spaceId, topic, space, readOnly, control }: { courseId: string; spaceId: string; topic: TopicSummary; space: SpaceInfo | undefined; readOnly: boolean; control: NativeVideoControl }) {
  const t = useTranslations('videoComments');
  const tc = useTranslations('community');
  const locale = useLocale();
  const [open, setOpen] = useState(false);
  const second = topic.videoSecond;
  const time = second === undefined ? null : formatSecond(second);
  const excerpt = topic.excerpt ?? (topic.hidden ? tc('wall.moderatedExcerpt') : null);
  const threadId = `video-comment-${topic.id}-thread`;
  return (
    <li className="grid gap-4 rounded-xl border border-border-subtle bg-bg-surface p-6">
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-sm">
        {second !== undefined && time ? (
          <Button size="sm" variant="secondary" aria-label={t('goToMinute', { time })} leading={<Play className="size-4" {...ICON} />} onClick={() => control.seek(second, true)}>
            <span className="tabular-nums">{time}</span>
          </Button>
        ) : null}
        <span className="font-medium text-fg-primary">{topic.author?.name ?? tc('author.deleted')}</span>
        <time dateTime={topic.createdAt} className="text-xs text-fg-muted">{relativeTime(topic.createdAt, locale)}</time>
      </div>
      {open ? null : excerpt ? <p className={topic.hidden ? 'text-sm italic text-fg-muted' : 'line-clamp-3 break-words text-sm text-fg-default'}>{excerpt}</p> : null}
      <div>
        <Button size="sm" variant="ghost" aria-expanded={open} aria-controls={threadId} onClick={() => setOpen((v) => !v)}>
          {topic.replyCount === 0 || readOnly ? t('viewComment') : t('replies', { count: topic.replyCount })}{time ? <>{' '}<span className="sr-only">{t('ofComment', { time })}</span></> : null}
        </Button>
      </div>
      {open ? <div id={threadId}><CommentThread courseId={courseId} spaceId={spaceId} topicId={topic.id} space={space} readOnly={readOnly} /></div> : null}
    </li>
  );
}

/** Lista de comentarios en el orden del servidor (por minuto). Un fallo con comentarios ya cargados no los oculta. */
function CommentList({ courseId, spaceId, space, readOnly, control }: { courseId: string; spaceId: string; space: SpaceInfo | undefined; readOnly: boolean; control: NativeVideoControl }) {
  const t = useTranslations('videoComments');
  const topics = useTopics(courseId, null, spaceId);
  const items = topics.data?.pages.flatMap((p) => p.items) ?? [];
  const retry = <Button size="sm" variant="secondary" onClick={() => void (topics.hasNextPage && items.length > 0 ? topics.fetchNextPage() : topics.refetch())}>{t('retry')}</Button>;
  if (topics.isPending) return <div className="grid gap-4" role="status" aria-label={t('loading')}><Skeleton className="h-20" /><Skeleton className="h-20" /></div>;
  if (topics.isError && items.length === 0) return <Alert tone="danger" action={retry}>{t('loadError')}</Alert>;
  if (items.length === 0) return <EmptyState title={t('empty')} description={readOnly ? t('emptyReadOnly') : t('emptyBody')} />;
  return (
    <div className="grid gap-5">
      {topics.isError ? <Alert tone="warning" action={retry}>{t('refreshError')}</Alert> : null}
      <ul aria-label={t('list')} className="grid gap-4">
        {items.map((topic) => <CommentItem key={topic.id} courseId={courseId} spaceId={spaceId} topic={topic} space={space} readOnly={readOnly} control={control} />)}
      </ul>
      <LoadMore hasNextPage={!!topics.hasNextPage} isFetching={topics.isFetchingNextPage} paused={topics.isError} onLoadMore={() => void topics.fetchNextPage()} label={t('loadMore')} />
    </div>
  );
}

function PanelBody({ courseId, video, control }: { courseId: string; video: VideoSpace; control: NativeVideoControl }) {
  const t = useTranslations('videoComments');
  const { toast } = useToast();
  const space = useSpace(courseId, { spaceId: video.spaceId }).data;
  const readOnly = !video.writable || space?.writable === false;
  const canComment = !readOnly && !!space?.canPost;
  /** Segundo fijado al abrir el formulario (el vídeo puede seguir corriendo); `null` = formulario cerrado. */
  const [anchor, setAnchor] = useState<number | null>(null);
  const button = useRef<HTMLButtonElement>(null);
  const refocus = useRef(false);

  // Al cerrar el formulario (publicar o cancelar) el foco vuelve al botón que lo abrió.
  useEffect(() => {
    if (anchor === null && refocus.current) { refocus.current = false; button.current?.focus(); }
  }, [anchor]);

  const open = () => {
    const second = Math.floor(control.currentTime());
    control.pause();
    setAnchor(second);
  };
  const close = () => { refocus.current = true; setAnchor(null); };

  return (
    <section aria-labelledby="video-comments-title" className="grid gap-6">
      <h4 id="video-comments-title" className="text-lg font-semibold text-fg-primary">{t('title')}</h4>
      {/* `VideoSpace` no dice por qué es de solo lectura; el espacio del foro sí (`courseReadOnly`: periodo cerrado). */}
      {readOnly ? (space?.courseReadOnly ? <ReadOnlyNotice /> : <Alert tone="info">{t('readOnly')}</Alert>) : null}
      {canComment ? (anchor === null
        ? <div><Button ref={button} leading={<MessageSquarePlus className="size-icon" {...ICON} />} onClick={open}>{t('commentNow')}</Button></div>
        : <CommentForm courseId={courseId} spaceId={video.spaceId} second={anchor} onCancel={close} onCreated={() => { toast({ title: t('published'), tone: 'success' }); close(); }} />) : null}
      <CommentList courseId={courseId} spaceId={video.spaceId} space={space} readOnly={readOnly} control={control} />
    </section>
  );
}

/**
 * Comentarios del vídeo S3 anclados a un minuto, bajo el reproductor. Solo existe si el servidor tiene espacio para el ítem
 * (404 u otro fallo: no se pinta nada, el vídeo se ve igual). `control` es el del <video>: lee el instante, salta y pausa.
 */
export function VideoCommentsPanel({ courseId, itemId, control }: { courseId: string; itemId: string; control: NativeVideoControl }) {
  const video = useVideoSpace(courseId, itemId);
  if (!video.data) return null;
  return <PanelBody courseId={courseId} video={video.data} control={control} />;
}
