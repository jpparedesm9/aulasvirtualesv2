'use client';
import dynamic from 'next/dynamic';
import { useEffect, useRef, useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Button, Skeleton, Textarea, useToast } from '@/components/ui';
import { uploadForumAttachment } from '@/lib/community/attachments';
import { communityErrorMessage } from '@/lib/community/errors';
import { useReply } from '@/lib/community/hooks';
import { BODY_PROBLEM_KEY, bodyProblem } from '@/lib/community/validate';
import { AttachmentsPicker, type PickedAttachment } from '../attachments-picker';

/** El editor se descarga solo cuando hay una respuesta que escribir. */
const Editor = dynamic(() => import('../editor').then((m) => m.Editor), { loading: () => <Skeleton className="h-40" /> });

const BODY_MAX = 10_000;

/**
 * Respuesta a un mensaje de nivel 0 o 1 (`parentId`). Con `disabledReason` (tema cerrado, espacio de solo lectura, sin permiso)
 * queda inerte y explica por qué, sin cargar el editor.
 */
export function ReplyBox({ courseId, topicId, parentId, disabledReason, onDone, onCancel, id = 'reply', spaceId, noAttachments = false }: {
  courseId: string; topicId: string; parentId: string; disabledReason?: string; onDone?: () => void; onCancel?: () => void; id?: string; spaceId?: string;
  /** Sin selector de adjuntos (los comentarios de un vídeo no los admiten). */
  noAttachments?: boolean;
}) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const { toast } = useToast();
  const reply = useReply(courseId, spaceId);
  const [body, setBody] = useState('');
  const [items, setItems] = useState<PickedAttachment[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // Cerrojo síncrono: un segundo clic en el mismo render no publica dos veces.
  const locked = useRef(false);
  const controller = useRef<AbortController | null>(null);
  useEffect(() => () => controller.current?.abort(), []);

  if (disabledReason) {
    return (
      <div className="grid gap-4">
        <Textarea aria-label={t('form.reply')} disabled rows={2} placeholder={t('form.replyPlaceholder')} aria-describedby={`${id}-reason`} />
        <p id={`${id}-reason`} className="text-sm text-fg-muted">{disabledReason}</p>
        <div className="flex justify-end"><Button disabled>{t('form.sendReply')}</Button></div>
      </div>
    );
  }

  const patch = (key: string, p: Partial<PickedAttachment>) => !controller.current?.signal.aborted && setItems((xs) => xs.map((x) => (x.key === key ? { ...x, ...p } : x)));

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (locked.current) return;
    const clean = body.trim();
    const unsupported = bodyProblem(clean);
    const problem = !clean ? t('form.bodyRequired') : clean.length > BODY_MAX ? t('form.bodyTooLong', { max: BODY_MAX })
      : unsupported ? t(BODY_PROBLEM_KEY[unsupported]) : null;
    setError(problem);
    setFormError(null);
    if (problem) return;
    locked.current = true;
    const ac = new AbortController();
    controller.current = ac;
    const { signal } = ac;
    setBusy(true);
    try {
      const ids: string[] = [];
      for (const it of items) {
        if (it.assetId) { ids.push(it.assetId); continue; }
        patch(it.key, { state: 'uploading', progress: 0 });
        try {
          const done = await uploadForumAttachment(courseId, it.file, { onProgress: (progress) => patch(it.key, { progress }), signal, spaceId });
          patch(it.key, { state: 'done', progress: 100, assetId: done.assetId });
          ids.push(done.assetId);
        } catch {
          if (signal.aborted) return;
          patch(it.key, { state: 'failed', progress: 0 });
          setFormError(t('form.uploadFailed', { name: it.file.name }));
          return;
        }
      }
      if (signal.aborted) return;
      await reply.mutateAsync({ topicId, parentId, body: clean, attachmentIds: ids });
      if (signal.aborted) return;
      setBody('');
      setItems([]);
      toast({ title: t('form.replySent'), tone: 'success' });
      onDone?.();
    } catch (err) {
      if (!signal.aborted) setFormError(communityErrorMessage(err, tErr));
    } finally {
      if (!signal.aborted) { locked.current = false; setBusy(false); }
    }
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-5">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Editor id={`${id}-body`} label={t('form.reply')} value={body} onChange={setBody} maxLength={BODY_MAX} invalid={!!error} disabled={busy} describedBy={error ? `${id}-error` : undefined} />
      {error ? <p id={`${id}-error`} className="text-sm text-status-danger-fg">{error}</p> : null}
      {noAttachments ? null : <AttachmentsPicker items={items} onChange={setItems} disabled={busy} />}
      <div className="flex justify-end gap-4">
        {onCancel ? <Button variant="ghost" onClick={onCancel} disabled={busy}>{t('form.cancel')}</Button> : null}
        <Button type="submit" loading={busy}>{t('form.sendReply')}</Button>
      </div>
    </form>
  );
}
