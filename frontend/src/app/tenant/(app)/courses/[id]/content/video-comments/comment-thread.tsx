'use client';
import dynamic from 'next/dynamic';
import { useTranslations } from 'next-intl';
import { Alert, Button, Skeleton } from '@/components/ui';
import { useTopicThread } from '@/lib/community/hooks';
import type { SpaceInfo } from '@/lib/community/types';
import { PostItem, type PostCaps } from '../../community/[topicId]/post-item';
import { PostReplies } from '../../community/[topicId]/post-replies';

const ReplyBox = dynamic(() => import('../../community/[topicId]/reply-box').then((m) => m.ReplyBox), { loading: () => <Skeleton className="h-40" /> });

/**
 * El hilo de un comentario (mensaje raíz, respuestas y caja de respuesta) con los componentes del foro, parametrizados por el espacio del vídeo.
 * Sin adjuntos ni «fijar»: un espacio de vídeo no los admite. Un fallo con datos ya cargados no oculta el hilo.
 */
export function CommentThread({ courseId, spaceId, topicId, space, readOnly }: { courseId: string; spaceId: string; topicId: string; space: SpaceInfo | undefined; readOnly: boolean }) {
  const t = useTranslations('videoComments');
  const tc = useTranslations('community');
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
  const replyReason = !writable ? t('readOnly') : topic.closed ? tc('moderation.closedNotice') : !canPost ? tc('reply.noPermission') : undefined;

  return (
    <div className="grid gap-5">
      {rootPost ? <PostItem courseId={courseId} topicId={topicId} spaceId={spaceId} post={rootPost} caps={caps} root noAttachments /> : null}
      <PostReplies courseId={courseId} topicId={topicId} spaceId={spaceId} posts={posts} caps={caps} noAttachments />
      {thread.isError ? <Alert tone="danger" action={retry}>{tc('topic.refreshError')}</Alert> : null}
      {thread.hasNextPage ? <div className="flex justify-center"><Button variant="secondary" loading={thread.isFetchingNextPage} onClick={() => void thread.fetchNextPage()}>{tc('replies.loadMore')}</Button></div> : null}
      {rootPost ? <ReplyBox courseId={courseId} topicId={topicId} spaceId={spaceId} parentId={rootPost.id} id={`reply-${topicId}`} disabledReason={replyReason} noAttachments /> : null}
    </div>
  );
}
