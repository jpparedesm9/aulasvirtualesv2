'use client';
import { ArrowLeft, CheckCircle2, Pin } from 'lucide-react';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import type { ReactNode } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Badge, Button, Skeleton, useToast } from '@/components/ui';
import { useMe } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import { communityBase } from '@/lib/community/constants';
import { communityErrorMessage } from '@/lib/community/errors';
import { useSetClosed, useSetPinned, useSpace, useTopicThread } from '@/lib/community/hooks';
import type { PostView, SpaceInfo } from '@/lib/community/types';
import { cn } from '@/lib/utils/cn';
import { PostItem, type PostCaps } from './post-item';

const ReplyBox = dynamic(() => import('./reply-box').then((m) => m.ReplyBox), { loading: () => <Skeleton className="h-40" /> });

function BackLink({ href, label }: { href: string; label: string }) {
  return (
    <Link href={href} className="inline-flex items-center gap-3 text-sm text-fg-link hover:underline focus-visible:focus-ring">
      <ArrowLeft className="size-icon" aria-hidden strokeWidth={1.75} />{label}
    </Link>
  );
}

/**
 * Un tema: raíz, respuestas de nivel 1 con las de nivel 2 sangradas debajo, «Ver más» y la caja de respuesta.
 * En una actividad se pasan `spaceId` (el motor del espacio), `basePath` (a dónde vuelve y dónde navega), `backLabel` y un `notice`
 * opcional sobre la conversación (p. ej. «publica tu respuesta para ver las de tus compañeros»).
 */
export function TopicView({ courseId, topicId, initialSpace, spaceId, basePath = communityBase(courseId), backLabel, notice, readOnlyReason, acceptAnswers = false }: {
  courseId: string; topicId: string; initialSpace?: SpaceInfo; spaceId?: string; basePath?: string; backLabel?: string; notice?: ReactNode; /** La actividad admite «aceptar respuestas» (solo existe en actividades). */ acceptAnswers?: boolean; /** Texto de solo lectura de la caja de respuesta (el muro: «el curso terminó»; una actividad, el suyo). */ readOnlyReason?: string;
}) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const router = useRouter();
  const { toast } = useToast();
  const thread = useTopicThread(courseId, topicId, spaceId);
  const space = useSpace(courseId, { spaceId, initialData: initialSpace }).data;
  const pin = useSetPinned(courseId, topicId, spaceId);
  const close = useSetClosed(courseId, topicId, spaceId);
  // Solo se pregunta quién es el usuario cuando la actividad admite respuestas aceptadas: el autor del tema también puede aceptar.
  const meId = useMe({ enabled: acceptAnswers && !!spaceId }).data?.id;

  const back = backLabel ?? t('replies.back');
  const gone = thread.isError && isApiError(thread.error) && thread.error.code === 'NOT_FOUND';
  // Un fallo con datos ya cargados (refresco o «Ver más») no desmonta el hilo: se pierden respuestas y borradores. Solo «no existe» lo sustituye.
  if (!thread.data || gone) {
    if (!thread.isError) return <div className="grid gap-5" role="status" aria-label={t('topic.loading')}><Skeleton className="h-10 w-64" /><Skeleton className="h-32" /><Skeleton className="h-24" /></div>;
    return (
      <div className="grid gap-5">
        <BackLink href={basePath} label={back} />
        <Alert tone="danger" action={gone ? undefined : <Button size="sm" variant="secondary" onClick={() => void thread.refetch()}>{t('wall.retry')}</Button>}>{gone ? t('topic.notFound') : t('errors.load')}</Alert>
      </div>
    );
  }

  const topic = thread.data.pages[0]!.topic;
  const seen = new Set<string>();
  const posts = thread.data.pages.flatMap((p) => p.posts).filter((p) => !seen.has(p.id) && !!seen.add(p.id));
  const rootPost = posts.find((p) => p.depth === 0);
  const level1 = posts.filter((p) => p.depth === 1);
  const childrenOf = (id: string): PostView[] => posts.filter((p) => p.depth === 2 && p.parentId === id);

  const writable = !!space?.writable;
  const canPost = !!space?.canPost;
  const canModerate = !!space?.canModerate;
  // El servidor decide en firme (autor del tema o moderador, actividad con la opción y espacio escribible); aquí solo se decide si se ofrece.
  const canAccept = !!spaceId && acceptAnswers && writable && (canModerate || (!!meId && topic.author?.id === meId));
  const accepted = posts.find((p) => p.accepted);
  const caps: PostCaps = { canReact: writable && canPost, canReply: writable && canPost && !topic.closed, canModerate, canAccept };
  const replyReason = !writable ? (readOnlyReason ?? t('readOnly.banner')) : topic.closed ? t('moderation.closedNotice') : !canPost ? t('reply.noPermission') : undefined;
  const title = topic.title ?? t(topic.hidden ? 'moderation.hiddenTitle' : 'topic.untitled');
  const goToWall = () => router.push(basePath);
  const done = (key: string) => () => toast({ title: t(key), tone: 'success' });
  const failed = (e: unknown) => toast({ title: communityErrorMessage(e, tErr), tone: 'danger' });

  return (
    <div className="grid gap-7">
      <BackLink href={basePath} label={back} />
      <header className="grid gap-4">
        <h1 className={cn('break-words text-2xl font-semibold tracking-tight text-fg-primary', topic.title === null && 'italic text-fg-muted')}>{title}</h1>
        <div className="flex flex-wrap items-center gap-3 text-xs">
          {spaceId ? null : <Badge size="sm">{t(`categories.${topic.category}`)}</Badge>}
          {topic.pinned ? <Badge size="sm" tone="accent"><Pin className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.pinned')}</Badge> : null}
          {topic.closed ? <Badge size="sm" tone="warning">{t('wall.closed')}</Badge> : null}
          {topic.resolved ? <Badge size="sm" tone="success"><CheckCircle2 className="size-4" aria-hidden strokeWidth={1.75} />{t('wall.resolved')}</Badge> : null}
          {/* La respuesta aceptada se queda en su sitio del hilo (el orden es cronológico): arriba solo hay un enlace a ella. */}
          {accepted ? <a href={`#post-${accepted.id}`} className="text-fg-link hover:underline focus-visible:focus-ring">{t('accept.jump')}</a> : null}
        </div>
        {canModerate ? (
          <div className="flex flex-wrap gap-3">
            <Button size="sm" variant="secondary" disabled={!writable} loading={pin.isPending}
              onClick={() => pin.mutate(!topic.pinned, { onSuccess: done(topic.pinned ? 'moderation.unpinnedDone' : 'moderation.pinnedDone'), onError: failed })}>{t(topic.pinned ? 'moderation.unpin' : 'moderation.pin')}</Button>
            <Button size="sm" variant="secondary" disabled={!writable} loading={close.isPending}
              onClick={() => close.mutate(!topic.closed, { onSuccess: done(topic.closed ? 'moderation.reopenedTopicDone' : 'moderation.closedDone'), onError: failed })}>{t(topic.closed ? 'moderation.reopenTopic' : 'moderation.close')}</Button>
          </div>
        ) : null}
      </header>

      {rootPost ? <PostItem courseId={courseId} topicId={topicId} spaceId={spaceId} post={rootPost} caps={caps} root onRootDeleted={goToWall} /> : null}

      <section aria-labelledby="replies-heading" className="grid gap-5">
        <h2 id="replies-heading" className="text-lg font-semibold text-fg-primary">{t('replies.title')}</h2>
        {notice}
        {level1.length === 0 ? (notice ? null : <p className="text-sm text-fg-muted">{t('replies.empty')}</p>) : (
          <ul className="grid gap-5">
            {level1.map((reply) => {
              const nested = childrenOf(reply.id);
              return (
                <li key={reply.id} className="grid gap-4">
                  <PostItem courseId={courseId} topicId={topicId} spaceId={spaceId} post={reply} caps={caps} />
                  {nested.length > 0 ? (
                    <ul className="grid gap-4 border-s-2 border-border-subtle ps-6 ms-5">
                      {nested.map((n) => <li key={n.id}><PostItem courseId={courseId} topicId={topicId} spaceId={spaceId} post={n} caps={caps} /></li>)}
                    </ul>
                  ) : null}
                </li>
              );
            })}
          </ul>
        )}
        {thread.isError ? (
          <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void (thread.hasNextPage ? thread.fetchNextPage() : thread.refetch())}>{t('wall.retry')}</Button>}>{t('topic.refreshError')}</Alert>
        ) : null}
        {thread.hasNextPage ? <div className="flex justify-center"><Button variant="secondary" loading={thread.isFetchingNextPage} onClick={() => void thread.fetchNextPage()}>{t('replies.loadMore')}</Button></div> : null}
      </section>

      {rootPost ? (
        <section aria-labelledby="reply-heading" className="grid gap-5">
          <h2 id="reply-heading" className="text-lg font-semibold text-fg-primary">{t('form.reply')}</h2>
          <ReplyBox courseId={courseId} topicId={topicId} spaceId={spaceId} parentId={rootPost.id} disabledReason={replyReason} />
        </section>
      ) : null}
    </div>
  );
}
