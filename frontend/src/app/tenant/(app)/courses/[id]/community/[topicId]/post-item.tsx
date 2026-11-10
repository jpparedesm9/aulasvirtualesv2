'use client';
import { CheckCircle2, Paperclip } from 'lucide-react';
import dynamic from 'next/dynamic';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { AlertDialog, AlertDialogContent, Avatar, Badge, Button, ClickToLoad, Skeleton, useToast } from '@/components/ui';
import { communityErrorMessage } from '@/lib/community/errors';
import { ForumMarkdown } from '@/lib/community/forum-markdown';
import { useAcceptAnswer, useDeletePost, useHidePost } from '@/lib/community/hooks';
import type { AttachmentView, PostView } from '@/lib/community/types';
import { safeAssetUrl } from '@/lib/site/safe-url';
import { cn } from '@/lib/utils/cn';
import { formatBytes, relativeTime } from '@/lib/utils/datetime';
import { ReactionBar } from './reaction-bar';

// Lo que solo se usa al actuar (responder, editar, reportar) se descarga entonces.
const ReplyBox = dynamic(() => import('./reply-box').then((m) => m.ReplyBox), { loading: () => <Skeleton className="h-40" /> });
const PostEditor = dynamic(() => import('./post-editor').then((m) => m.PostEditor), { loading: () => <Skeleton className="h-40" /> });
const ReportDialog = dynamic(() => import('./report-dialog').then((m) => m.ReportDialog));

export interface PostCaps {
  /** Reaccionar: espacio escribible y permiso de participar. */
  canReact: boolean;
  /** Responder: además, el tema no está cerrado. */
  canReply: boolean;
  canModerate: boolean;
  /** Aceptar o quitar la respuesta aceptada: la actividad lo permite, el espacio es escribible y quien mira es el autor del tema o modera. */
  canAccept: boolean;
}

function imageLink(url: string, filename: string) {
  return (
    <a href={url} target="_blank" rel="noopener noreferrer" className="block rounded-md focus-visible:focus-ring">
      <img src={url} alt={filename} loading="lazy" decoding="async" className="max-h-64 max-w-full rounded-md border border-border-subtle object-contain" />
    </a>
  );
}

function Attachments({ items }: { items: AttachmentView[] }) {
  const t = useTranslations('community.post');
  const tds = useTranslations('common.dataSaver');
  // Con el ahorro de datos las imágenes adjuntas esperan al clic; se decide al montar para no desmontar una ya mostrada.
  const { active } = useDataSaver();
  const [saver] = useState(() => active);
  if (items.length === 0) return null;
  return (
    <ul aria-label={t('attachments')} className="flex flex-wrap items-start gap-4">
      {items.map((a) => ({ ...a, url: safeAssetUrl(a.url) })).map((a) => (
        <li key={a.assetId} className="max-w-full">
          {a.url === null ? (
            // isSafeUrl (https o ruta interna) más el http a localhost del almacenamiento de desarrollo; otra URL no se enlaza ni carga.
            <span className="inline-flex max-w-full items-center gap-3 px-4 py-3 text-sm text-fg-muted">
              <Paperclip className="size-icon shrink-0" aria-hidden strokeWidth={1.75} />
              <span className="min-w-0 break-all">{a.filename}</span>
            </span>
          ) : a.contentType.startsWith('image/') ? (
            saver ? <ClickToLoad label={tds('viewImage')} title={a.filename} meta={formatBytes(a.sizeBytes)} className="w-full max-w-sm">{imageLink(a.url, a.filename)}</ClickToLoad> : imageLink(a.url, a.filename)
          ) : (
            <a href={a.url} download={a.filename} rel="noopener noreferrer"
              className="inline-flex max-w-full items-center gap-3 rounded-md px-4 py-3 text-sm text-fg-link ring-1 ring-inset ring-border-subtle hover:bg-fill-subtle focus-visible:focus-ring">
              <Paperclip className="size-icon shrink-0" aria-hidden strokeWidth={1.75} />
              <span className="min-w-0 break-all">{a.filename}</span>
              <span className="shrink-0 text-xs text-fg-muted">({formatBytes(a.sizeBytes)})</span>
            </a>
          )}
        </li>
      ))}
    </ul>
  );
}

/** «Marcar como aceptada» / «Quitar respuesta aceptada»: aceptar reemplaza a la anterior; el botón solo existe donde `caps.canAccept`. */
function AcceptControl({ courseId, topicId, spaceId, post }: { courseId: string; topicId: string; spaceId: string; post: PostView }) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const { toast } = useToast();
  const accept = useAcceptAnswer(courseId, topicId, spaceId);
  const next = post.accepted ? null : post.id;
  return (
    <Button size="sm" variant="ghost" loading={accept.isPending}
      onClick={() => accept.mutate(next, {
        onSuccess: () => toast({ title: t(next ? 'accept.markedDone' : 'accept.removedDone'), tone: 'success' }),
        onError: (e) => toast({ title: communityErrorMessage(e, tErr), tone: 'danger' }),
      })}>{t(post.accepted ? 'accept.remove' : 'accept.mark')}</Button>
  );
}

/**
 * Un mensaje del tema. `root`: es la raíz (borrarla borra el tema y lleva de vuelta al muro). `flat` es la presentación del diálogo
 * del tema: sin tarjeta, con avatar, y con `heading` (el título) entre el autor y el texto.
 */
export function PostItem({ courseId, topicId, post, caps, root = false, onRootDeleted, spaceId, noAttachments = false, flat = false, heading }: {
  courseId: string; topicId: string; post: PostView; caps: PostCaps; root?: boolean; onRootDeleted?: () => void; spaceId?: string; flat?: boolean; heading?: React.ReactNode;
  /** Sin adjuntos al responder (espacio de comentarios de un vídeo). */
  noAttachments?: boolean;
}) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const locale = useLocale();
  const { toast } = useToast();
  const del = useDeletePost(courseId, topicId, spaceId);
  const hide = useHidePost(courseId, topicId, spaceId);
  const [editing, setEditing] = useState(false);
  const [replying, setReplying] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const [reportOpen, setReportOpen] = useState(false);
  const [reportMounted, setReportMounted] = useState(false);

  const visible = post.body !== null && !post.deleted;
  const authorName = post.author?.name ?? t('author.deleted');
  const metaId = `post-${post.id}-meta`;
  // Las dos primeras capas admiten respuesta; la de nivel 2 no tiene botón.
  const canReplyHere = caps.canReply && post.depth === 1;

  const toggleHidden = () => hide.mutate({ postId: post.id, hidden: !post.hidden }, {
    onSuccess: () => toast({ title: t(post.hidden ? 'moderation.unhiddenDone' : 'moderation.hiddenDone'), tone: 'success' }),
    onError: (e) => toast({ title: communityErrorMessage(e, tErr), tone: 'danger' }),
  });

  const confirmDelete = async () => {
    await del.mutateAsync({ postId: post.id, root });
    toast({ title: t('form.deleted'), tone: 'success' });
    setConfirming(false);
    if (root) onRootDeleted?.();
  };

  return (
    <article id={`post-${post.id}`} aria-labelledby={metaId} data-accepted={post.accepted ? 'true' : undefined}
      className={cn('grid scroll-mt-24 gap-5',
        flat ? cn('gap-4', post.accepted && 'rounded-xl p-5 ring-1 ring-status-success') : cn('rounded-xl border bg-bg-surface p-6', post.accepted ? 'border-status-success ring-1 ring-status-success' : 'border-border-subtle'))}>
      <header id={metaId} className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm">
        {flat && visible ? <Avatar name={authorName} size={root ? 'lg' : 'md'} /> : null}
        {flat && visible ? (
          <div className="grid">
            <span className="font-semibold text-fg-primary">{authorName}</span>
            <time dateTime={post.createdAt} className="text-xs text-fg-muted">{relativeTime(post.createdAt, locale)}</time>
          </div>
        ) : null}
        {!flat && visible ? <span className="font-medium text-fg-primary">{authorName}</span> : null}
        {flat && visible ? null : <time dateTime={post.createdAt} className="text-xs text-fg-muted">{relativeTime(post.createdAt, locale)}</time>}
        {post.editedAt && visible ? <span className="text-xs text-fg-muted">({t('form.edited')})</span> : null}
        {post.hidden && visible ? <Badge tone="warning" size="sm">{t('post.removedBadge')}</Badge> : null}
        {post.accepted && visible ? <Badge tone="success" size="sm"><CheckCircle2 className="size-4" aria-hidden strokeWidth={1.75} />{t('post.acceptedBadge')}</Badge> : null}
      </header>
      {heading}

      {post.deleted ? <p className="text-sm italic text-fg-muted">{t('post.deletedByAuthor')}</p> : null}
      {!post.deleted && post.body === null ? <p className="text-sm italic text-fg-muted">{t('post.removed')}</p> : null}

      {visible ? (
        <>
          {post.hidden && !caps.canModerate ? <p className="text-xs text-fg-muted">{t('moderation.hiddenForAuthor')}</p> : null}
          {editing
            ? <PostEditor courseId={courseId} topicId={topicId} spaceId={spaceId} postId={post.id} initial={post.body ?? ''} onClose={() => setEditing(false)} />
            : <div className="text-sm text-fg-default"><ForumMarkdown source={post.body ?? ''} /></div>}
          <Attachments items={post.attachments} />
          <ReactionBar courseId={courseId} topicId={topicId} spaceId={spaceId} post={post} disabled={!caps.canReact} />
          {!editing ? (
            <div className="flex flex-wrap items-center gap-2">
              {canReplyHere ? <Button size="sm" variant="ghost" aria-expanded={replying} aria-label={t('form.replyTo', { name: authorName })} onClick={() => setReplying((v) => !v)}>{t('form.reply')}</Button> : null}
              {post.canEdit ? <Button size="sm" variant="ghost" onClick={() => setEditing(true)}>{t('form.edit')}</Button> : null}
              {post.canDelete ? <Button size="sm" variant="ghost" onClick={() => setConfirming(true)}>{t('form.delete')}</Button> : null}
              {caps.canReact && !post.canEdit ? <Button size="sm" variant="ghost" onClick={() => { setReportMounted(true); setReportOpen(true); }}>{t('report.action')}</Button> : null}
              {caps.canAccept && spaceId && post.depth > 0 && !post.hidden ? <AcceptControl courseId={courseId} topicId={topicId} spaceId={spaceId} post={post} /> : null}
              {caps.canModerate ? <Button size="sm" variant="ghost" loading={hide.isPending} onClick={toggleHidden}>{t(post.hidden ? 'moderation.unhide' : 'moderation.hide')}</Button> : null}
            </div>
          ) : null}
          {replying && canReplyHere ? <ReplyBox courseId={courseId} topicId={topicId} spaceId={spaceId} parentId={post.id} id={`reply-${post.id}`} noAttachments={noAttachments} onDone={() => setReplying(false)} onCancel={() => setReplying(false)} /> : null}
        </>
      ) : null}

      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        <AlertDialogContent title={t('post.deleteTitle')} description={t('form.deleteConfirm')} confirmLabel={t('form.delete')} cancelLabel={t('form.cancel')} tone="danger"
          onConfirm={confirmDelete} onError={(e) => toast({ title: communityErrorMessage(e, tErr), tone: 'danger' })} />
      </AlertDialog>
      {reportMounted ? <ReportDialog courseId={courseId} spaceId={spaceId} postId={post.id} open={reportOpen} onOpenChange={setReportOpen} /> : null}
    </article>
  );
}
