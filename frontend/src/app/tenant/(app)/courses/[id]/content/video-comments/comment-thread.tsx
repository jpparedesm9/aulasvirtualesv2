'use client';
import dynamic from 'next/dynamic';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Alert, Button, LoadMore, Skeleton } from '@/components/ui';
import { useTopicThread } from '@/lib/community/hooks';
import type { SpaceInfo } from '@/lib/community/types';
import { PostItem, type PostCaps } from '../../community/[topicId]/post-item';
import { PostReplies } from '../../community/[topicId]/post-replies';

const ReplyBox = dynamic(() => import('../../community/[topicId]/reply-box').then((m) => m.ReplyBox), { loading: () => <Skeleton className="h-40" /> });

/**
 * Caja de respuesta al comentario: el botón «Responder» la monta (y con ella el editor, que se descarga entonces). El foco entra en el editor al
 * aparecer y vuelve al botón al cancelar o enviar.
 */
function ReplyToComment({ courseId, spaceId, topicId, parentId }: { courseId: string; spaceId: string; topicId: string; parentId: string }) {
  const t = useTranslations('community');
  const [open, setOpen] = useState(false);
  const button = useRef<HTMLButtonElement>(null);
  const box = useRef<HTMLDivElement>(null);
  const refocus = useRef(false);
  const id = `reply-${topicId}`;
  // El editor llega en otro chunk: se espera a que aparezca su textarea para llevarle el foco.
  useEffect(() => {
    const el = box.current;
    if (!open || !el) return;
    const focus = () => { const ta = el.querySelector('textarea'); if (ta) { ta.focus(); return true; } return false; };
    if (focus()) return;
    const observer = new MutationObserver(() => { if (focus()) observer.disconnect(); });
    observer.observe(el, { childList: true, subtree: true });
    return () => observer.disconnect();
  }, [open]);
  useEffect(() => {
    if (!open && refocus.current) { refocus.current = false; button.current?.focus(); }
  }, [open]);
  const close = () => { refocus.current = true; setOpen(false); };
  if (!open) return <div><Button ref={button} size="sm" variant="secondary" aria-expanded={false} onClick={() => setOpen(true)}>{t('form.reply')}</Button></div>;
  return <div ref={box}><ReplyBox courseId={courseId} topicId={topicId} spaceId={spaceId} parentId={parentId} id={id} noAttachments onDone={close} onCancel={close} /></div>;
}

/**
 * El hilo de un comentario (mensaje raíz, respuestas y caja de respuesta) con los componentes del foro, parametrizados por el espacio del vídeo.
 * Sin adjuntos ni «fijar»: un espacio de vídeo no los admite. Un fallo con datos ya cargados no oculta el hilo.
 */
export function CommentThread({ courseId, spaceId, topicId, space, readOnly }: { courseId: string; spaceId: string; topicId: string; space: SpaceInfo | undefined; readOnly: boolean }) {
  const t = useTranslations('videoComments');
  const tc = useTranslations('community');
  const tp = useTranslations('periods');
  const thread = useTopicThread(courseId, topicId, spaceId);
  const retry = <Button size="sm" variant="secondary" onClick={() => void (thread.hasNextPage ? thread.fetchNextPage() : thread.refetch())}>{t('retry')}</Button>;

  if (!thread.data) {
    if (!thread.isError) return <div role="status" aria-label={t('threadLoading')} className="grid gap-4"><Skeleton className="h-24" /><Skeleton className="h-16" /></div>;
    return <Alert tone="danger" action={retry}>{t('loadError')}</Alert>;
  }

  const topic = thread.data.pages[0]!.topic;
  const seen = new Set<string>();
  const posts = thread.data.pages.flatMap((p) => p.posts).filter((p) => !seen.has(p.id) && !!seen.add(p.id));
  const rootPost = posts.find((p) => p.depth === 0);
  const writable = !readOnly && !!space?.writable;
  const canPost = !!space?.canPost;
  const caps: PostCaps = { canReact: writable && canPost, canReply: writable && canPost && !topic.closed, canModerate: !!space?.canModerate, canAccept: false };
  const replyReason = !writable ? (space?.courseReadOnly ? tp('readOnlyNotice') : t('readOnly')) : topic.closed ? tc('moderation.closedNotice') : !canPost ? tc('reply.noPermission') : undefined;

  return (
    <div className="grid gap-5">
      {rootPost ? <PostItem courseId={courseId} topicId={topicId} spaceId={spaceId} post={rootPost} caps={caps} root noAttachments /> : null}
      <PostReplies courseId={courseId} topicId={topicId} spaceId={spaceId} posts={posts} caps={caps} noAttachments />
      {thread.isError ? <Alert tone="danger" action={retry}>{tc('topic.refreshError')}</Alert> : null}
      <LoadMore hasNextPage={!!thread.hasNextPage} isFetching={thread.isFetchingNextPage} paused={thread.isError} onLoadMore={() => void thread.fetchNextPage()} label={tc('replies.loadMore')} />
      {rootPost ? (replyReason ? <p className="text-sm text-fg-muted">{replyReason}</p> : <ReplyToComment courseId={courseId} spaceId={spaceId} topicId={topicId} parentId={rootPost.id} />) : null}
    </div>
  );
}
