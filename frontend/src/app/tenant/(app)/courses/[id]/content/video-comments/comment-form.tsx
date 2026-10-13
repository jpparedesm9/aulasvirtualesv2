'use client';
import dynamic from 'next/dynamic';
import { useEffect, useRef, useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Button, Skeleton } from '@/components/ui';
import { communityErrorMessage } from '@/lib/community/errors';
import { useCreateTopic } from '@/lib/community/hooks';
import { BODY_PROBLEM_KEY, bodyProblem } from '@/lib/community/validate';
import { formatSecond } from '@/lib/video-comments/time';

/** La caja de escritura del foro (otro chunk, compartido con él): no se descarga hasta que alguien comenta. */
const Composer = dynamic(() => import('../../community/composer').then((m) => m.Composer), { loading: () => <Skeleton className="h-24" /> });


const BODY_MAX = 10_000;

/**
 * Formulario de un comentario anclado al segundo `second` (ya fijado al abrirlo: el vídeo puede seguir corriendo). Solo viaja `{ body, videoSecond }`:
 * un espacio de vídeo no admite título, categoría ni adjuntos. El envío queda bloqueado mientras vuela y se aborta al desmontar.
 */
export function CommentForm({ courseId, spaceId, second, onCreated, onCancel }: { courseId: string; spaceId: string; second: number; onCreated: () => void; onCancel: () => void }) {
  const t = useTranslations('videoComments');
  const tc = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const create = useCreateTopic(courseId, spaceId);
  const heading = useRef<HTMLHeadingElement>(null);
  const [body, setBody] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // `busy` se lee de la clausura (un segundo clic en el mismo render lo vería falso): el cerrojo síncrono evita publicar dos veces.
  const locked = useRef(false);
  const controller = useRef<AbortController | null>(null);
  useEffect(() => { heading.current?.focus(); return () => controller.current?.abort(); }, []);

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (locked.current) return;
    const clean = body.trim();
    const unsupported = bodyProblem(clean);
    const problem = !clean ? tc('form.bodyRequired') : clean.length > BODY_MAX ? tc('form.bodyTooLong', { max: BODY_MAX })
      : unsupported ? tc(BODY_PROBLEM_KEY[unsupported]) : null;
    setError(problem);
    setFormError(null);
    if (problem) return;
    locked.current = true;
    const ac = new AbortController();
    controller.current = ac;
    const { signal } = ac;
    setBusy(true);
    try {
      await create.mutateAsync({ body: clean, videoSecond: second });
      if (signal.aborted) return;
      onCreated();
    } catch (err) {
      if (!signal.aborted) setFormError(communityErrorMessage(err, tErr));
    } finally {
      // También tras publicar se libera (si no se desmontó): el cierre lo decide quien usa el formulario; el cerrojo solo protege el envío en vuelo.
      if (!signal.aborted) { locked.current = false; setBusy(false); }
    }
  };

  return (
    <form onSubmit={submit} noValidate aria-labelledby="video-comment-form-title" className="grid gap-5 rounded-xl border border-border-subtle bg-bg-surface p-6">
      <h5 id="video-comment-form-title" ref={heading} tabIndex={-1} className="text-base font-semibold text-fg-primary focus:outline-none">{t('formTitle', { time: formatSecond(second) })}</h5>
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Composer id="video-comment-body" label={t('body')} value={body} onChange={setBody} maxLength={BODY_MAX} invalid={!!error} disabled={busy} minRows={2} describedBy={error ? 'video-comment-body-error' : undefined} />
      {error ? <p id="video-comment-body-error" className="text-sm text-status-danger-fg">{error}</p> : null}
      <div className="flex justify-end gap-4">
        <Button variant="ghost" onClick={onCancel} disabled={busy}>{t('cancel')}</Button>
        <Button type="submit" loading={busy}>{busy ? t('publishing') : t('publish')}</Button>
      </div>
    </form>
  );
}
