'use client';
import { useQuery } from '@tanstack/react-query';
import { useLocale, useTimeZone, useTranslations } from 'next-intl';
import { useMemo, useRef, useState } from 'react';
import { SiteRenderer } from '@/components/site/site-renderer';
import { Button, Dialog, DialogContent, DialogFooter, FormMessage, RadioGroup, Spinner } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { PickerCourse } from '@/lib/site/client';
import type { SiteContent, SiteCourse, SiteHomeAdmin } from '@/lib/site/types';
import type { AutosaveStatus } from './use-autosave';
import { isVersionConflict } from './home-api';

export interface Revision { id: string; version: number; note: string | null; createdAt: string; createdBy: string | null }

export interface HistoryDialogProps {
  locale: string;
  defaultLocale: string;
  /** assetId -> URL del editor; las imágenes que no estén se omiten en la vista previa. */
  assets: Record<string, string>;
  /** Cursos que el editor ya conoce (para los cursos destacados de la vista previa). */
  courses: Record<string, PickerCourse>;
  status: AutosaveStatus;
  /** El documento entero pasa el esquema. */
  valid: boolean;
  hasUnsaved: () => boolean;
  /** Guarda lo pendiente (rechaza si no se puede). */
  flush: () => Promise<SiteContent>;
  /** Versión del borrador que conoce el servidor, leída al enviar (`expectedVersion`). */
  getVersion: () => number;
  /** El servidor rechazó la restauración por `VERSION_CONFLICT`: el editor pasa al estado de conflicto. */
  onConflict: () => void;
  /** El servidor ya restauró: el editor adopta la vista devuelta. */
  onRestored: (view: SiteHomeAdmin, version: number) => void;
  onClose: () => void;
  onCloseFocus: (e: Event) => void;
}

const fail = (e: unknown, t: (k: string) => string, fallback: string) =>
  isApiError(e) && e.status === 403 ? t('errors.forbidden') : isApiError(e) && e.status === 404 ? t('errors.notFound') : t(fallback);

/** Historial: revisiones publicadas, vista previa de solo lectura y «Restaurar al borrador» (solo el borrador; lo publicado no cambia). */
export function HistoryDialog({ locale, defaultLocale, assets, courses, status, valid, hasUnsaved, flush, getVersion, onConflict, onRestored, onClose, onCloseFocus }: HistoryDialogProps) {
  const t = useTranslations('admin.site.history');
  const tc = useTranslations('common');
  const formatLocale = useLocale();
  const timeZone = useTimeZone(); // la del usuario (Providers), no la del navegador
  const [selectedId, setSelectedId] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const backRef = useRef<HTMLButtonElement>(null);

  const list = useQuery({ queryKey: ['site-home-revisions'], queryFn: () => api.get<Revision[]>('tenant/site/home/revisions'), staleTime: 0, gcTime: 0 });
  const revisions = list.data;
  const selected = revisions?.find((r) => r.id === selectedId) ?? null;
  const detail = useQuery({
    queryKey: ['site-home-revision', selectedId], enabled: selected !== null, staleTime: Infinity,
    queryFn: () => api.get<{ content: SiteContent }>(`tenant/site/home/revisions/${selectedId}`),
  });
  const content = detail.data?.content;
  const previewCourses = useMemo<SiteCourse[]>(() => {
    if (!content) return [];
    const out: SiteCourse[] = [];
    for (const b of content.blocks) {
      if (b.type !== 'featuredCourses') continue;
      for (const id of b.props.courseIds) { const c = courses[id]; if (c?.visible) out.push({ id: c.id, fullName: c.fullName, summary: c.summary }); }
    }
    return out;
  }, [content, courses]);

  const date = (iso: string) => {
    const d = new Date(iso);
    return Number.isNaN(d.getTime()) ? iso : new Intl.DateTimeFormat(formatLocale, { dateStyle: 'medium', timeStyle: 'short', timeZone }).format(d);
  };
  // Por qué no se puede restaurar (lo lee el lector de pantalla en el botón desactivado).
  const reason = !selected ? 'select' : status === 'conflict' ? 'conflict' : !valid ? 'invalid' : null;
  const canRestore = reason === null && content !== undefined;

  const restore = async () => {
    if (!selected) return;
    setBusy(true);
    setError(null);
    try {
      if (hasUnsaved()) {
        try { await flush(); } catch { setError(t('errors.needsSave')); return; }
      }
      const view = await api.post<SiteHomeAdmin>(`tenant/site/home/revisions/${selected.id}/restore`, { expectedVersion: getVersion() });
      onRestored(view, selected.version);
    } catch (e) {
      if (isVersionConflict(e)) { onConflict(); onClose(); return; }
      setError(fail(e, t, 'errors.restore'));
    } finally {
      setBusy(false);
    }
  };

  const startConfirm = () => {
    setConfirming(true);
    setTimeout(() => backRef.current?.focus(), 0);
  };

  return (
    <Dialog open onOpenChange={(open) => { if (!open && !busy) onClose(); }}>
      <DialogContent title={t('title')} description={t('description')} closeLabel={tc('close')} size="lg" className="max-h-[calc(100dvh-2rem)] max-w-4xl overflow-y-auto" onCloseAutoFocus={onCloseFocus}>
        <div className="grid gap-6 md:grid-cols-[16rem_minmax(0,1fr)]">
          <div className="min-w-0">
            {list.isPending ? <p role="status" className="flex items-center gap-3 text-sm text-fg-muted"><Spinner />{t('loading')}</p> : null}
            {list.isError ? (
              <div className="grid justify-items-start gap-3">
                <FormMessage tone="error" role="alert">{fail(list.error, t, 'errors.load')}</FormMessage>
                <Button size="sm" variant="secondary" onClick={() => void list.refetch()}>{tc('retry')}</Button>
              </div>
            ) : null}
            {revisions && revisions.length === 0 ? <p className="text-sm text-fg-muted">{t('empty')}</p> : null}
            {revisions && revisions.length > 0 ? (
              <div aria-busy={busy} onKeyDownCapture={(e) => { if (busy && e.key.startsWith('Arrow')) { e.preventDefault(); e.stopPropagation(); } }}>
              <RadioGroup aria-label={t('listLabel')} value={selectedId} className="max-h-96 gap-3 overflow-y-auto pr-1"
                onValueChange={(v) => { if (busy) return; setSelectedId(v); setConfirming(false); setError(null); }}
                options={revisions.map((r) => ({
                  value: r.id,
                  label: t('version', { version: r.version }),
                  description: (
                    <>
                      <span className="block">{t('publishedOn', { date: date(r.createdAt) })}</span>
                      {r.createdBy ? <span className="block">{t('author', { author: r.createdBy })}</span> : null}
                      {r.note ? <span className="block break-words">{t('note', { note: r.note })}</span> : null}
                    </>
                  ),
                }))} />
              </div>
            ) : null}
          </div>
          <div className="min-w-0">
            {!selected ? <p className="text-sm text-fg-muted">{t('previewHint')}</p> : null}
            {selected && detail.isPending ? <p role="status" className="flex items-center gap-3 text-sm text-fg-muted"><Spinner />{t('previewLoading')}</p> : null}
            {selected && detail.isError ? (
              <div className="grid justify-items-start gap-3">
                <FormMessage tone="error" role="alert">{fail(detail.error, t, 'errors.preview')}</FormMessage>
                <Button size="sm" variant="secondary" onClick={() => void detail.refetch()}>{tc('retry')}</Button>
              </div>
            ) : null}
            {selected && content ? (
              // Región con desplazamiento: se llega con el teclado. El contenido es solo para mirar (`inert`: sin foco ni clics).
              <div role="region" tabIndex={0} aria-label={t('previewLabel', { version: selected.version })} className="max-h-96 overflow-y-auto rounded-lg border border-border-subtle bg-bg-page focus-visible:focus-ring">
                {content.blocks.length === 0 ? <p className="p-6 text-center text-sm text-fg-muted">{t('previewEmpty')}</p> : (
                  <div inert className="pointer-events-none select-none">
                    <SiteRenderer content={content} locale={locale} defaultLocale={defaultLocale} assets={assets} courses={previewCourses}
                      signedIn={false} registrationOpen={false} demoteHeadings />
                  </div>
                )}
              </div>
            ) : null}
          </div>
        </div>
        {error ? <FormMessage tone="error" role="alert" className="mt-6">{error}</FormMessage> : null}
        {confirming && selected ? (
          <div role="alert" className="mt-6 grid gap-2 rounded-lg border border-border-default bg-bg-surface p-6 text-sm">
            <p className="font-medium text-fg-primary">{t('confirm.title', { version: selected.version })}</p>
            <p className="text-fg-muted">{t('confirm.description')}</p>
            {hasUnsaved() ? <p className="text-fg-muted">{t('confirm.pending')}</p> : null}
          </div>
        ) : null}
        <DialogFooter>
          {confirming ? (
            <>
              <Button ref={backRef} variant="secondary" disabled={busy} onClick={() => setConfirming(false)}>{tc('back')}</Button>
              <Button variant="danger" loading={busy} onClick={restore}>{t('confirm.action')}</Button>
            </>
          ) : (
            <>
              <Button variant="secondary" onClick={onClose}>{tc('close')}</Button>
              <Button disabled={!canRestore} aria-describedby={reason ? 'history-restore-reason' : undefined} onClick={startConfirm}>{t('restore')}</Button>
              {reason ? <span id="history-restore-reason" className="sr-only">{t(`reason.${reason}`)}</span> : null}
            </>
          )}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
