'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Dialog, DialogContent, Link, Skeleton, Spinner } from '@/components/ui';
import { useDeleteRecording, useRecordingPlayback, useRecordings } from '@/lib/calendar/hooks';
import type { RecordingView } from '@/lib/calendar/types';
import { formatBytes } from '@/lib/utils/datetime';
import { formatDuration } from '../content/item-meta';
import { PublishRecordingDialog } from './publish-recording-dialog';
import { courseItemHref, dateTime, recordingErrorKey, shortDate } from './recordings-shared';

/** El motor de grabación avisa con este código de una sesión en la que nadie habló ni compartió nada. */
const EMPTY_RECORDING = 'rtk-errored';

/**
 * Grabaciones de la reunión de un evento (solo para quien lo edita): estado, inicio, duración y tamaño de cada una y, según su estado, «Ver»,
 * «Publicar en el curso…» (con la unidad del evento, `defaultSectionId`, propuesta) o «Eliminar». Se refresca sola mientras alguna sigue en curso. El enlace firmado de «Ver» solo vive en el diálogo.
 * En un curso de solo lectura (`readOnly`: periodo cerrado) se listan y se ven, pero no se publican ni se eliminan (el servidor responde 409).
 */
export function RecordingsPanel({ eventId, courseId, eventTitle = '', timezone, defaultSectionId, readOnly = false }: {
  eventId: string; courseId: string | null; eventTitle?: string; timezone?: string; defaultSectionId?: string; readOnly?: boolean;
}) {
  const t = useTranslations('calendar.recordings');
  const tc = useTranslations('common');
  const locale = useLocale();
  const { active: saver } = useDataSaver();
  const { data, isPending, isError, refetch } = useRecordings(eventId);
  const playback = useRecordingPlayback(eventId);
  const remove = useDeleteRecording(eventId);
  const [viewing, setViewing] = useState<RecordingView | null>(null);
  const [publishing, setPublishing] = useState<RecordingView | null>(null);
  const [deleting, setDeleting] = useState<RecordingView | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const view = (r: RecordingView) => { setViewing(r); playback.mutate(r.id); };
  const closeView = () => { setViewing(null); playback.reset(); };
  const confirmDelete = async () => {
    if (!deleting) return;
    setActionError(null);
    await remove.mutateAsync(deleting.id);
    setDeleting(null);
  };

  const retryAlert = (
    <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void refetch()}>{t('retry')}</Button>}>{t('loadError')}</Alert>
  );
  if (isPending) return <Skeleton className="h-16" />;
  // el error sustituye a la lista solo si no hay nada que mostrar (`isError && !data`; tras `isPending` sin datos solo queda el error): un
  // sondeo fallido con datos en caché los conserva, con un aviso y «Reintentar» encima
  if (!data) return retryAlert;
  return (
    <section className="grid gap-4" aria-label={t('title')}>
      <h3 className="text-sm font-semibold text-fg-primary">{t('title')}</h3>
      {isError ? retryAlert : null}
      {actionError ? <Alert tone="danger" onDismiss={() => setActionError(null)} dismissLabel={tc('close')}>{actionError}</Alert> : null}
      {courseId === null ? <p className="text-sm text-fg-muted">{t('institutionNote')}</p> : null}
      {/* `aria-live`: cuando el sondeo cambia el estado de una fila (de «Procesando» a «Lista») se anuncia sin quitar el foco. */}
      <div aria-live="polite">
        {data.length === 0 ? (
          <p className="text-sm text-fg-muted">{t('empty')}</p>
        ) : (
          <ul className="grid gap-3">
            {data.map((r) => (
              <RecordingRow key={r.id} recording={r} courseId={courseId} timezone={timezone} locale={locale} readOnly={readOnly}
                onView={() => view(r)} onPublish={() => setPublishing(r)} onDelete={() => setDeleting(r)} />
            ))}
          </ul>
        )}
      </div>
      <Dialog open={viewing !== null} onOpenChange={(open) => { if (!open) closeView(); }}>
        {viewing ? (
          <DialogContent size="lg" title={t('viewTitle', { date: shortDate(viewing.startedAt, locale, timezone) })} closeLabel={tc('close')}>
            {playback.isError ? (
              <Alert tone="danger">{t(recordingErrorKey(playback.error))}</Alert>
            ) : playback.data ? (
              <video className="aspect-video w-full rounded-lg bg-black" src={playback.data.url} controls preload={saver ? 'none' : 'metadata'} playsInline />
            ) : (
              <div className="flex items-center gap-4 text-sm text-fg-muted" role="status"><Spinner />{t('viewLoading')}</div>
            )}
          </DialogContent>
        ) : null}
      </Dialog>
      {publishing && courseId !== null ? (
        <PublishRecordingDialog eventId={eventId} courseId={courseId} recording={publishing} eventTitle={eventTitle} timezone={timezone} defaultSectionId={defaultSectionId} onClose={() => setPublishing(null)} />
      ) : null}
      <AlertDialog open={deleting !== null} onOpenChange={(open) => { if (!open) setDeleting(null); }}>
        {deleting ? (
          <AlertDialogContent title={t('deleteConfirmTitle')} description={t('deleteConfirm')} confirmLabel={t('delete')} cancelLabel={tc('cancel')} tone="danger"
            onConfirm={confirmDelete} onError={(err) => { setDeleting(null); setActionError(t(recordingErrorKey(err))); }} />
        ) : null}
      </AlertDialog>
    </section>
  );
}

function RecordingRow({ recording: r, courseId, timezone, locale, readOnly, onView, onPublish, onDelete }: {
  recording: RecordingView; courseId: string | null; timezone?: string; locale: string; readOnly: boolean; onView: () => void; onPublish: () => void; onDelete: () => void;
}) {
  const t = useTranslations('calendar.recordings');
  const context = t('ofDate', { date: shortDate(r.startedAt, locale, timezone) });
  /** Nombre accesible = texto visible + contexto de la fila («Ver» → «Ver grabación del 3 nov»): empieza por lo que se ve (etiqueta en el nombre). */
  const named = (label: string) => ({ 'aria-label': `${label} ${context}` });
  const processing = r.status === 'RECORDING' || r.status === 'UPLOADING' || r.status === 'IMPORTING';
  const published = r.publishedItemId !== null;
  const statusLabel = r.status === 'FAILED' ? t(r.error === EMPTY_RECORDING ? 'emptyRecording' : 'failed') : t(`status.${r.status}`);
  return (
    <li className="grid gap-3 rounded-lg border border-border-subtle p-5">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm">
        <Badge size="sm" tone={r.status === 'READY' ? 'success' : r.status === 'FAILED' ? 'danger' : 'neutral'} dot={processing}>{statusLabel}</Badge>
        {r.startedAt ? <time dateTime={r.startedAt} className="font-medium text-fg-primary">{dateTime(r.startedAt, locale, timezone)}</time> : null}
        {r.durationSeconds != null ? <span className="text-fg-muted">{t('duration', { value: formatDuration(r.durationSeconds) })}</span> : null}
        {r.sizeBytes != null ? <span className="text-fg-muted">{t('size', { value: formatBytes(r.sizeBytes) })}</span> : null}
      </div>
      {!processing ? (
        <div className="flex flex-wrap items-center gap-3">
          {r.status === 'READY' ? <Button variant="secondary" size="sm" onClick={onView} {...named(t('view'))}>{t('view')}</Button> : null}
          {r.status === 'READY' && !published && courseId !== null && !readOnly ? <Button variant="secondary" size="sm" onClick={onPublish} {...named(t('publish'))}>{t('publish')}</Button> : null}
          {published && courseId !== null ? (
            <>
              <span className="text-sm font-medium text-fg-primary">{t('published')}</span>
              <Link size="sm" href={courseItemHref(courseId, r.publishedItemId as string)} {...named(t('publishedLink'))}>{t('publishedLink')}</Link>
              {readOnly ? null : <span className="text-sm text-fg-muted">{t('deletePublished')}</span>}
            </>
          ) : readOnly ? null : (
            <Button variant="ghost" size="sm" className="text-status-danger-fg" onClick={onDelete} {...named(t('delete'))}>{t('delete')}</Button>
          )}
        </div>
      ) : null}
    </li>
  );
}
