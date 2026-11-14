'use client';
import { FileArchive, Folder, Package, Upload } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState } from 'react';
import { Alert, Badge, Button, FormMessage, ProgressBar, Skeleton, useToast } from '@/components/ui';
import { useMaterialQuota } from '@/lib/material/hooks';
import { failureReasonText, scormErrorMessage } from '@/lib/scorm/errors';
import { scormStaffKey, useScormStaff } from '@/lib/scorm/hooks';
import type { PackageStatus, ScormPackage, TocNode } from '@/lib/scorm/types';
import { packageProblem, uploadScormPackage } from '@/lib/scorm/upload';
import { formatBytes } from '@/lib/utils/datetime';
import { useQueryClient } from '@tanstack/react-query';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const TONE: Record<PackageStatus, 'info' | 'success' | 'danger' | 'warning'> = { PROCESSING: 'info', READY: 'success', FAILED: 'danger', UNAVAILABLE: 'warning' };

/**
 * Pestaña «Paquete»: el vigente (versión, estado con su motivo, módulos), el reemplazo en curso si lo hay y «Reemplazar paquete». Mientras
 * un paquete procesa, la actividad se relee sola cada 3 s (`useScormStaff`).
 */
export function ScormPackageTab({ courseId, itemId }: { courseId: string; itemId: string }) {
  const t = useTranslations('scorm.package');
  const tc = useTranslations('common');
  const tf = useTranslations('scorm.failure');
  const q = useScormStaff(courseId, itemId);
  if (q.isPending) return <div className="grid gap-4" aria-busy="true"><Skeleton className="h-16" /><Skeleton className="h-16" /></div>;
  if (!q.data) return <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void q.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>;
  const { current, replacement, canEdit, readOnly } = q.data;
  const busy = current?.status === 'PROCESSING' || replacement?.status === 'PROCESSING';
  return (
    <div className="grid gap-7">
      <section aria-labelledby={`${itemId}-current`} className="grid gap-5">
        <h3 id={`${itemId}-current`} className="text-base font-semibold text-fg-primary">{t('heading')}</h3>
        {current ? <PackageCard pkg={current} /> : <p className="text-sm text-fg-muted">{t('noPackage')}</p>}
      </section>
      {replacement ? (
        <section aria-labelledby={`${itemId}-replacement`} className="grid gap-5">
          <h3 id={`${itemId}-replacement`} className="text-base font-semibold text-fg-primary">{t('replacementHeading')}</h3>
          {replacement.status === 'FAILED'
            ? <Alert tone="danger" title={t('replacementFailed')}>{failureReasonText(replacement.failureReason, (k) => tf(k))}</Alert>
            : <Alert tone="info">{t('replacementProcessing')}</Alert>}
        </section>
      ) : null}
      <Replace courseId={courseId} itemId={itemId} disabled={!canEdit || readOnly || busy} busy={busy} readOnly={readOnly} canEdit={canEdit} />
    </div>
  );
}

function PackageCard({ pkg }: { pkg: ScormPackage }) {
  const t = useTranslations('scorm.package');
  const tf = useTranslations('scorm.failure');
  const version = pkg.version === '2004' ? t('version2004') : pkg.version === '1.2' ? t('version12') : t('versionPending');
  return (
    <div className="grid gap-5">
      <dl className="grid gap-x-8 gap-y-2 text-sm sm:grid-cols-2">
        <div className="flex flex-wrap gap-x-2"><dt className="text-fg-muted">{t('version')}:</dt><dd className="font-medium text-fg-primary">{version}</dd></div>
        <div className="flex flex-wrap items-center gap-x-2"><dt className="text-fg-muted">{t('status')}:</dt><dd><Badge size="sm" tone={TONE[pkg.status]}>{t(`statusLabel.${pkg.status}`)}</Badge></dd></div>
        {pkg.status === 'READY' ? (
          <>
            <div className="flex flex-wrap gap-x-2"><dt className="text-fg-muted">{t('files', { count: pkg.fileCount })}</dt></div>
            <div className="flex flex-wrap gap-x-2"><dt className="text-fg-muted">{t('size')}:</dt><dd className="font-medium text-fg-primary">{formatBytes(pkg.unzippedBytes)}</dd></div>
          </>
        ) : null}
      </dl>
      {pkg.status === 'PROCESSING' ? <p role="status" className="text-sm text-fg-muted">{t('processing')}</p> : null}
      {pkg.status === 'FAILED' ? <Alert tone="danger" title={t('failed')}>{failureReasonText(pkg.failureReason, (k) => tf(k))}</Alert> : null}
      {pkg.status === 'UNAVAILABLE' ? <Alert tone="warning">{t('unavailable')}</Alert> : null}
      {pkg.status === 'READY' ? <Tree toc={pkg.toc} /> : null}
    </div>
  );
}

function Tree({ toc }: { toc: TocNode[] }) {
  const t = useTranslations('scorm.package');
  const ids = new Set(toc.map((n) => n.id));
  const children = new Map<string | null, TocNode[]>();
  for (const n of toc) {
    // Un padre que ya no está en el índice (módulos sueltos de un reproceso): el nodo cuelga de la raíz.
    const parent = n.parentId && ids.has(n.parentId) ? n.parentId : null;
    children.set(parent, [...(children.get(parent) ?? []), n]);
  }
  if (toc.length === 0) return <p className="text-sm text-fg-muted">{t('treeEmpty')}</p>;
  const level = (parent: string | null, label?: string) => (
    <ul aria-label={label} className="grid gap-1 pl-0 [&_ul]:ml-5 [&_ul]:mt-1 [&_ul]:border-l [&_ul]:border-border-subtle [&_ul]:pl-4">
      {(children.get(parent) ?? []).map((n) => {
        const Icon = n.kind === 'FOLDER' ? Folder : n.kind === 'ASSET' ? FileArchive : Package;
        return (
          <li key={n.id} className="grid gap-1 text-sm">
            <span className="flex flex-wrap items-center gap-2"><Icon {...ICON} className="size-icon-sm text-fg-muted" /><span className="text-fg-primary">{n.title}</span><span className="text-xs text-fg-muted">{t(`kind.${n.kind}`)}</span></span>
            {children.has(n.id) ? level(n.id) : null}
          </li>
        );
      })}
    </ul>
  );
  return level(null, t('tree'));
}

function Replace({ courseId, itemId, disabled, busy, readOnly, canEdit }: { courseId: string; itemId: string; disabled: boolean; busy: boolean; readOnly: boolean; canEdit: boolean }) {
  const t = useTranslations('scorm.package');
  const ta = useTranslations('scorm.add');
  const te = useTranslations('scorm.errors');
  const { toast } = useToast();
  const qc = useQueryClient();
  const uid = useId();
  const input = useRef<HTMLInputElement>(null);
  const { data: quota } = useMaterialQuota(courseId, canEdit);
  const [progress, setProgress] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const uploading = progress !== null;
  // Cerrar la pestaña (o el panel) a mitad de una subida la cancela: no se cierra el alta de un paquete que nadie espera.
  const abort = useRef<AbortController | null>(null);
  useEffect(() => () => abort.current?.abort(), []);

  const pick = async (file: File | null) => {
    if (!file) return;
    setError(null);
    const problem = packageProblem(file, quota?.maxFileBytes);
    if (problem) { setError(problem === 'type' ? ta('fileType') : ta('fileTooLarge', { max: formatBytes(quota?.maxFileBytes) })); if (input.current) input.current.value = ''; return; }
    setProgress(0);
    const controller = new AbortController();
    abort.current = controller;
    try {
      await uploadScormPackage(courseId, itemId, file, { onProgress: setProgress, signal: controller.signal });
      toast({ title: t('replaced'), tone: 'success' });
    } catch (e) {
      if ((e as Error).name !== 'AbortError') setError(scormErrorMessage(e, te));
    } finally {
      setProgress(null);
      if (input.current) input.current.value = '';
      // Con el paquete nuevo `PROCESSING` (o un 409 que cambió el estado) la actividad se relee y empieza el sondeo.
      await qc.invalidateQueries({ queryKey: scormStaffKey(courseId, itemId) });
    }
  };

  return (
    <div className="grid gap-3">
      <div className="flex flex-wrap items-center gap-4">
        <input ref={input} id={`${uid}-file`} type="file" accept=".zip,application/zip,application/x-zip-compressed" className="sr-only" tabIndex={-1} aria-label={t('replaceFile')}
          onChange={(e) => void pick(e.target.files?.[0] ?? null)} />
        <Button variant="secondary" disabled={disabled || uploading} loading={uploading} leading={<Upload {...ICON} />} aria-describedby={`${uid}-help`} onClick={() => input.current?.click()}>{t('replace')}</Button>
      </div>
      {uploading ? <ProgressBar value={progress} label={t('uploading')} showValue /> : null}
      <FormMessage id={`${uid}-help`}>
        {readOnly ? t('readOnly') : busy ? t('replaceBusy') : t('replaceHelp', { max: quota ? formatBytes(quota.maxFileBytes) : '…' })}
      </FormMessage>
      {error ? <Alert tone="danger">{error}</Alert> : null}
    </div>
  );
}
