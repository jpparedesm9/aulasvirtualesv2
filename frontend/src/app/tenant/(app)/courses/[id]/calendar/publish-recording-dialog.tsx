'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, Field, Input, Link, Select, Skeleton } from '@/components/ui';
import { usePublishRecording } from '@/lib/calendar/hooks';
import type { RecordingView } from '@/lib/calendar/types';
import { useCourseMaterial } from '@/lib/material/hooks';
import { courseItemHref, mediumDate, recordingErrorKey, shortDate } from './recordings-shared';

const TITLE_MAX = 200;

/**
 * «Publicar en el curso…»: elige la sección (las del contenido del curso) y el título (por defecto «<evento> — <fecha>») y crea el vídeo del curso
 * con la grabación. La sección parte de `defaultSectionId` (la unidad del evento) y se puede cambiar. Al terminar muestra «Publicada» con el
 * enlace al ítem; los errores del servidor (ya publicada, sin espacio…) salen como alerta.
 */
export function PublishRecordingDialog({ eventId, courseId, recording, eventTitle, timezone, defaultSectionId = '', onClose }: {
  eventId: string; courseId: string; recording: RecordingView; eventTitle: string; timezone?: string; defaultSectionId?: string; onClose: () => void;
}) {
  const t = useTranslations('calendar.recordings');
  const tc = useTranslations('common');
  const locale = useLocale();
  const material = useCourseMaterial(courseId, 'editor');
  const publish = usePublishRecording(eventId, courseId);
  const [sectionId, setSectionId] = useState(defaultSectionId);
  const [title, setTitle] = useState(() => (recording.startedAt ? t('defaultTitle', { title: eventTitle, date: mediumDate(recording.startedAt, locale, timezone) }) : eventTitle).slice(0, TITLE_MAX));
  const [itemId, setItemId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const sections = material.data?.sections ?? [];
  const valid = sectionId !== '' && title.trim() !== '';
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!valid || publish.isPending) return;
    setError(null);
    try {
      const done = await publish.mutateAsync({ rid: recording.id, sectionId, title: title.trim() });
      setItemId(done.itemId);
    } catch (err) {
      setError(t(recordingErrorKey(err)));
    }
  };
  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent title={t('publishTitle')} description={t('ofDate', { date: shortDate(recording.startedAt, locale, timezone) })} closeLabel={tc('close')}>
        {itemId ? (
          <div className="grid gap-5">
            <Alert tone="success">{t('published')}</Alert>
            <Link variant="button" size="sm" className="justify-self-start" href={courseItemHref(courseId, itemId)}>{t('publishedLink')}</Link>
          </div>
        ) : material.isPending ? (
          <div className="grid gap-5" role="status" aria-label={tc('loading')}><Skeleton className="h-10" /><Skeleton className="h-10" /></div>
        ) : material.isError ? (
          <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void material.refetch()}>{t('retry')}</Button>}>{t('loadError')}</Alert>
        ) : (
          <form className="grid gap-6" onSubmit={submit} noValidate>
            <Field htmlFor="recording-section" label={t('publishSection')} required requiredLabel={tc('required')}
              help={sections.length === 0 ? t('publishNoSections') : undefined}>
              <Select id="recording-section" value={sectionId} onValueChange={setSectionId} placeholder={t('publishSectionPlaceholder')} disabled={publish.isPending || sections.length === 0}
                options={sections.map((s) => ({ value: s.id, label: s.title }))} />
            </Field>
            <Field htmlFor="recording-title" label={t('publishName')} required requiredLabel={tc('required')}>
              <Input id="recording-title" value={title} maxLength={TITLE_MAX} disabled={publish.isPending} onChange={(e) => setTitle(e.target.value)} />
            </Field>
            {error ? <Alert tone="danger">{error}</Alert> : null}
            <div className="flex flex-col-reverse gap-4 sm:flex-row sm:justify-end">
              <Button type="button" variant="secondary" disabled={publish.isPending} onClick={onClose}>{tc('cancel')}</Button>
              <Button type="submit" loading={publish.isPending} disabled={!valid}>{t('publishSubmit')}</Button>
            </div>
          </form>
        )}
      </DialogContent>
    </Dialog>
  );
}
