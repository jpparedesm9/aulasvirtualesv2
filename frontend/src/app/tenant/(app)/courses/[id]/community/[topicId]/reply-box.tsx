'use client';
import { useEffect, useRef, useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Avatar, Button, useToast } from '@/components/ui';
import { useMe } from '@/lib/api/hooks';
import { uploadForumAttachment } from '@/lib/community/attachments';
import { communityErrorMessage } from '@/lib/community/errors';
import { useReply } from '@/lib/community/hooks';
import { BODY_PROBLEM_KEY, bodyProblem } from '@/lib/community/validate';
import type { PickedAttachment } from '../attachments-picker';
import { Composer } from '../composer';

const BODY_MAX = 10_000;

/**
 * Caja de comentario al estilo de Skool: avatar, una píldora que crece al escribir (con adjuntar, enlace, vídeo y emoji dentro) y, mientras
 * se escribe, «Cancelar» y «Comentar». Responde a un mensaje de nivel 0 o 1 (`parentId`). Con `disabledReason` (tema cerrado, espacio de
 * solo lectura, sin permiso) queda inerte y explica por qué. Con `onCancel` (respuesta a un comentario) los botones se muestran siempre y
 * la caja toma el foco al abrirse.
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
  const me = useMe().data;
  const [active, setActive] = useState(false);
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
      <div className="grid gap-3">
        <Composer id={`${id}-body`} label={t('form.reply')} value="" onChange={() => undefined} disabled placeholder={t('form.replyPlaceholder')} describedBy={`${id}-reason`} />
        <p id={`${id}-reason`} className="px-2 text-sm text-fg-muted">{disabledReason}</p>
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
      setActive(false);
      toast({ title: t('form.replySent'), tone: 'success' });
      onDone?.();
    } catch (err) {
      if (!signal.aborted) setFormError(communityErrorMessage(err, tErr));
    } finally {
      if (!signal.aborted) { locked.current = false; setBusy(false); }
    }
  };

  // Los botones salen mientras se escribe y se quedan si el foco pasa a ellos (el clic en «Comentar» no los desmonta).
  const showActions = !!onCancel || active || body !== '' || items.length > 0 || busy;
  const track = (e: React.FocusEvent<HTMLFormElement>) => setActive(e.currentTarget.contains(e.relatedTarget as Node | null) || e.type === 'focus');

  return (
    <form onSubmit={submit} noValidate onFocus={track} onBlur={track} className="grid gap-4">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <div className="flex items-start gap-4">
        {me?.displayName ? <Avatar name={me.displayName} size="md" className="mt-1" /> : null}
        <div className="grid min-w-0 flex-1 gap-3">
          <Composer id={`${id}-body`} label={t('form.reply')} value={body} onChange={setBody} maxLength={BODY_MAX} invalid={!!error} disabled={busy} autoFocus={!!onCancel}
            placeholder={t(onCancel ? 'form.replyPlaceholder' : 'form.commentPlaceholder')} describedBy={error ? `${id}-error` : undefined}
            attach={noAttachments ? undefined : { items, onChange: setItems }} />
          {error ? <p id={`${id}-error`} className="px-2 text-sm text-status-danger-fg">{error}</p> : null}
          {showActions ? (
            <div className="flex justify-end gap-3">
              <Button variant="ghost" onClick={() => { setBody(''); setItems([]); setError(null); setActive(false); onCancel?.(); }} disabled={busy}>{t('form.cancel')}</Button>
              <Button type="submit" loading={busy}>{t('form.sendReply')}</Button>
            </div>
          ) : null}
        </div>
      </div>
    </form>
  );
}
