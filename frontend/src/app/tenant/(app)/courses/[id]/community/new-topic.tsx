'use client';
import { useEffect, useRef, useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Button, Dialog, DialogContent, Field, Input, Select } from '@/components/ui';
import { uploadForumAttachment } from '@/lib/community/attachments';
import { COMMUNITY_CATEGORIES } from '@/lib/community/constants';
import { communityErrorMessage } from '@/lib/community/errors';
import { useCreateTopic } from '@/lib/community/hooks';
import type { ForumCategory, SpaceInfo } from '@/lib/community/types';
import { BODY_PROBLEM_KEY, bodyProblem } from '@/lib/community/validate';
import type { PickedAttachment } from './attachments-picker';
import { Composer } from './composer';

const TITLE_MAX = 200;
const BODY_MAX = 10_000;

/**
 * Se abre como un diálogo sobre el muro (como en Skool). `spaceId`: en una actividad el tema se crea en su espacio (sin categorías: siempre
 * «General»). Al publicar no cambia de página: avisa con `onCreated(id)` y quien lo monta (muro o actividad) cierra el formulario y abre el
 * tema en su propio diálogo (`?tema=`), así el usuario sigue donde estaba.
 */
export function NewTopic({ courseId, space, onClose, onCreated, spaceId }: { courseId: string; space: SpaceInfo; onClose: () => void; onCreated: (topicId: string) => void; spaceId?: string }) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const create = useCreateTopic(courseId, spaceId);
  const [category, setCategory] = useState<ForumCategory>('GENERAL');
  const [title, setTitle] = useState('');
  const [body, setBody] = useState('');
  const [items, setItems] = useState<PickedAttachment[]>([]);
  const [errors, setErrors] = useState<{ title?: string; body?: string }>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // `busy` se lee de la clausura (un segundo clic en el mismo render lo vería falso): el cerrojo síncrono evita publicar dos veces.
  const locked = useRef(false);
  const controller = useRef<AbortController | null>(null);
  // Al salir de la página se aborta la subida en curso y el envío deja de crear el tema o navegar.
  useEffect(() => () => controller.current?.abort(), []);

  // «Anuncios» solo con el permiso (el backend lo exige también); `canAnnounce` ya implica un espacio escribible al llegar aquí.
  const options = COMMUNITY_CATEGORIES.filter((c) => c !== 'ANNOUNCEMENTS' || (space.canAnnounce && space.writable)).map((c) => ({ value: c, label: t(`categories.${c}`) }));
  const patch = (key: string, p: Partial<PickedAttachment>) => !controller.current?.signal.aborted && setItems((xs) => xs.map((x) => (x.key === key ? { ...x, ...p } : x)));

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (locked.current) return;
    const cleanTitle = title.trim();
    const cleanBody = body.trim();
    const unsupported = bodyProblem(cleanBody);
    const next = {
      title: !cleanTitle ? t('form.titleRequired') : cleanTitle.length > TITLE_MAX ? t('form.titleTooLong', { max: TITLE_MAX }) : undefined,
      body: !cleanBody ? t('form.bodyRequired') : cleanBody.length > BODY_MAX ? t('form.bodyTooLong', { max: BODY_MAX })
        : unsupported ? t(BODY_PROBLEM_KEY[unsupported]) : undefined,
    };
    setErrors(next);
    setFormError(null);
    if (next.title || next.body) return;
    locked.current = true;
    const ac = new AbortController();
    controller.current = ac;
    const { signal } = ac;
    let reported = false;
    setBusy(true);
    try {
      // Los adjuntos ya subidos (de un intento anterior) no se vuelven a subir.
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
      const created = await create.mutateAsync({ category, title: cleanTitle, body: cleanBody, attachmentIds: ids });
      if (signal.aborted) return;
      reported = true;
      onCreated(created.topic.id);
    } catch (err) {
      if (!signal.aborted) setFormError(communityErrorMessage(err, tErr));
    } finally {
      // Tras publicar el formulario sigue bloqueado hasta que quien lo monta lo desmonte (evita un segundo tema); solo un fallo lo libera.
      if (!reported && !signal.aborted) { locked.current = false; setBusy(false); }
    }
  };

  return (
    <Dialog open onOpenChange={(open) => { if (!open && !busy) onClose(); }}>
      <DialogContent title={t('form.title')} size="lg" closeLabel={t('form.close')} onInteractOutside={(e) => { if (busy || body.trim()) e.preventDefault(); }}>
        <form onSubmit={submit} noValidate className="grid gap-6">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          {space.kind === 'ACTIVITY' ? null : (
            <Field htmlFor="topic-category" label={t('form.category')}>
              <Select id="topic-category" value={category} onValueChange={(v) => setCategory(v as ForumCategory)} options={options} disabled={busy} />
            </Field>
          )}
          <Field htmlFor="topic-title" label={t('form.topicTitle')} error={errors.title} required>
            <Input id="topic-title" value={title} maxLength={TITLE_MAX} placeholder={t('form.topicTitleHelp')} onChange={(e) => setTitle(e.target.value)} disabled={busy} />
          </Field>
          <div className="grid gap-3">
            <label htmlFor="topic-body" className="text-sm font-medium text-fg-default">{t('form.body')}</label>
            <Composer id="topic-body" label={t('form.body')} value={body} onChange={setBody} maxLength={BODY_MAX} invalid={!!errors.body} disabled={busy} minRows={5}
              placeholder={t('form.bodyPlaceholder')} describedBy={errors.body ? 'topic-body-error' : undefined} attach={{ items, onChange: setItems }} />
            {errors.body ? <p id="topic-body-error" className="px-2 text-sm text-status-danger-fg">{errors.body}</p> : null}
          </div>
          <div className="flex justify-end gap-4">
            <Button variant="ghost" onClick={onClose} disabled={busy}>{t('form.cancel')}</Button>
            <Button type="submit" loading={busy}>{busy ? t('form.publishing') : t('form.publish')}</Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}
