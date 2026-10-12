'use client';
import dynamic from 'next/dynamic';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { useTranslations } from 'next-intl';
import { Alert, Button, Field, Input, Select, Skeleton } from '@/components/ui';
import { uploadForumAttachment } from '@/lib/community/attachments';
import { COMMUNITY_CATEGORIES } from '@/lib/community/constants';
import { communityErrorMessage } from '@/lib/community/errors';
import { useCreateTopic } from '@/lib/community/hooks';
import type { ForumCategory, SpaceInfo } from '@/lib/community/types';
import { AttachmentsPicker, type PickedAttachment } from './attachments-picker';

/** El editor (barra, vista previa y renderizado) va en su propio chunk: el muro no lo descarga hasta abrir «Nuevo tema». */
const Editor = dynamic(() => import('./editor').then((m) => m.Editor), { loading: () => <Skeleton className="h-40" /> });

const TITLE_MAX = 200;
const BODY_MAX = 10_000;

export function NewTopic({ courseId, space, onClose }: { courseId: string; space: SpaceInfo; onClose: () => void }) {
  const t = useTranslations('community');
  const tErr = useTranslations('community.errors');
  const router = useRouter();
  const create = useCreateTopic(courseId);
  const [category, setCategory] = useState<ForumCategory>('GENERAL');
  const [title, setTitle] = useState('');
  const [body, setBody] = useState('');
  const [items, setItems] = useState<PickedAttachment[]>([]);
  const [errors, setErrors] = useState<{ title?: string; body?: string }>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  // «Anuncios» solo con el permiso (el backend lo exige también); `canAnnounce` ya implica un espacio escribible al llegar aquí.
  const options = COMMUNITY_CATEGORIES.filter((c) => c !== 'ANNOUNCEMENTS' || (space.canAnnounce && space.writable)).map((c) => ({ value: c, label: t(`categories.${c}`) }));
  const patch = (key: string, p: Partial<PickedAttachment>) => setItems((xs) => xs.map((x) => (x.key === key ? { ...x, ...p } : x)));

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (busy) return;
    const cleanTitle = title.trim();
    const cleanBody = body.trim();
    const next = {
      title: !cleanTitle ? t('form.titleRequired') : cleanTitle.length > TITLE_MAX ? t('form.titleTooLong', { max: TITLE_MAX }) : undefined,
      body: !cleanBody ? t('form.bodyRequired') : cleanBody.length > BODY_MAX ? t('form.bodyTooLong', { max: BODY_MAX }) : undefined,
    };
    setErrors(next);
    setFormError(null);
    if (next.title || next.body) return;
    setBusy(true);
    try {
      // Los adjuntos ya subidos (de un intento anterior) no se vuelven a subir.
      const ids: string[] = [];
      for (const it of items) {
        if (it.assetId) { ids.push(it.assetId); continue; }
        patch(it.key, { state: 'uploading', progress: 0 });
        try {
          const done = await uploadForumAttachment(courseId, it.file, { onProgress: (progress) => patch(it.key, { progress }) });
          patch(it.key, { state: 'done', progress: 100, assetId: done.assetId });
          ids.push(done.assetId);
        } catch {
          patch(it.key, { state: 'failed', progress: 0 });
          setFormError(t('form.uploadFailed', { name: it.file.name }));
          return;
        }
      }
      const created = await create.mutateAsync({ category, title: cleanTitle, body: cleanBody, attachmentIds: ids });
      router.push(`/courses/${encodeURIComponent(courseId)}/community/${encodeURIComponent(created.topic.id)}`);
    } catch (err) {
      setFormError(communityErrorMessage(err, tErr));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} noValidate aria-labelledby="new-topic-title" className="grid gap-6 rounded-xl border border-border-subtle bg-bg-surface p-7">
      <h2 id="new-topic-title" className="text-lg font-semibold text-fg-primary">{t('form.title')}</h2>
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="topic-category" label={t('form.category')}>
        <Select id="topic-category" value={category} onValueChange={(v) => setCategory(v as ForumCategory)} options={options} disabled={busy} />
      </Field>
      <Field htmlFor="topic-title" label={t('form.topicTitle')} help={t('form.topicTitleHelp')} error={errors.title} required>
        <Input id="topic-title" value={title} maxLength={TITLE_MAX} onChange={(e) => setTitle(e.target.value)} disabled={busy} />
      </Field>
      <div className="grid gap-4">
        <span className="text-sm font-medium text-fg-default">{t('form.body')}</span>
        <Editor id="topic-body" label={t('form.body')} value={body} onChange={setBody} maxLength={BODY_MAX} invalid={!!errors.body} disabled={busy} describedBy={errors.body ? 'topic-body-error' : undefined} />
        {errors.body ? <p id="topic-body-error" className="text-sm text-status-danger-fg">{errors.body}</p> : null}
      </div>
      <div className="grid gap-4">
        <span className="text-sm font-medium text-fg-default">{t('form.attachments')}</span>
        <AttachmentsPicker items={items} onChange={setItems} disabled={busy} />
      </div>
      <div className="flex justify-end gap-4">
        <Button variant="ghost" onClick={onClose} disabled={busy}>{t('form.cancel')}</Button>
        <Button type="submit" loading={busy}>{busy ? t('form.publishing') : t('form.publish')}</Button>
      </div>
    </form>
  );
}
