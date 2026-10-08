'use client';
import { Upload } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input, ProgressBar, useToast } from '@/components/ui';
import type { MaterialQuotaDto } from '@/lib/api/types';
import { materialErrorMessage } from '@/lib/material/errors';
import { contentTypeOf, isAllowedMaterialType, isVideoFile, titleFromFilename } from '@/lib/material/files';
import { useMaterialQuota, type MaterialActions } from '@/lib/material/hooks';
import { formatBytes } from '@/lib/utils/datetime';

export function AddFileDialog({ open, onOpenChange, courseId, sectionId, actions, onCloseAutoFocus }: { open: boolean; onOpenChange: (open: boolean) => void; courseId: string; sectionId: string; actions: MaterialActions; onCloseAutoFocus?: (e: Event) => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { data: quota } = useMaterialQuota(courseId, open);
  const abortRef = useRef<AbortController | null>(null);
  const [uploading, setUploading] = useState(false);
  const change = (o: boolean) => { if (!o) abortRef.current?.abort(); onOpenChange(o); };
  return (
    <Dialog open={open} onOpenChange={change}>
      <DialogContent title={t('fileTitle')} description={t('fileBody', { max: quota ? formatBytes(quota.maxFileBytes) : '…' })} closeLabel={tc('close')} onCloseAutoFocus={onCloseAutoFocus}
        // Una subida en curso no se cancela en silencio con un clic fuera o Escape; Cancelar y la X siguen abortándola a propósito.
        onInteractOutside={(e) => { if (uploading) e.preventDefault(); }} onEscapeKeyDown={(e) => { if (uploading) e.preventDefault(); }}>
        <FileForm sectionId={sectionId} actions={actions} quota={quota} abortRef={abortRef} onBusyChange={setUploading} onClose={() => change(false)} />
      </DialogContent>
    </Dialog>
  );
}

function FileForm({ sectionId, actions, quota, abortRef, onBusyChange, onClose }: { sectionId: string; actions: MaterialActions; quota: MaterialQuotaDto | undefined; abortRef: { current: AbortController | null }; onBusyChange: (busy: boolean) => void; onClose: () => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const fileId = useId();
  const titleId = useId();
  const [file, setFile] = useState<File | null>(null);
  const [title, setTitle] = useState('');
  const [titleTouched, setTitleTouched] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [progress, setProgress] = useState<number | null>(null);

  /** Comprobación antes de subir (spec §6: «comprobación antes de subir»); el backend vuelve a comprobarlo todo. */
  const problem = (f: File): string | null => {
    if (isVideoFile(f)) return t('fileVideo');
    if (!isAllowedMaterialType(contentTypeOf(f))) return t('fileTypeInvalid');
    if (quota && f.size > quota.maxFileBytes) return t('fileTooLarge', { max: formatBytes(quota.maxFileBytes) });
    if (quota && quota.fileBytesUsed + f.size > quota.fileBytesLimit) {
      return t('quotaExceeded', { available: formatBytes(Math.max(0, quota.fileBytesLimit - quota.fileBytesUsed)) });
    }
    return null;
  };

  const pick = (f: File | null) => {
    setFile(f);
    setError(f ? problem(f) : null);
    // No se pisa un título que la persona ya escribió.
    if (f && !titleTouched) setTitle(titleFromFilename(f.name));
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!file) { setError(t('fileRequired')); return; }
    const p = problem(file);
    if (p) { setError(p); return; }
    const controller = new AbortController();
    abortRef.current = controller;
    setProgress(0);
    setError(null);
    try {
      await actions.uploadFile(sectionId, file, { title, onProgress: setProgress, signal: controller.signal });
      toast({ title: t('created'), tone: 'success' });
      onClose();
    } catch (err) {
      setProgress(null);
      if ((err as Error).name !== 'AbortError') setError(materialErrorMessage(err, t, t('uploadFailed')));
    }
  };

  const busy = progress !== null;
  useEffect(() => { onBusyChange(busy); return () => onBusyChange(false); }, [busy, onBusyChange]);
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor={fileId} label={t('fileLabel')} error={error ?? undefined} required requiredLabel={tc('required')}>
        <Input id={fileId} type="file" onChange={(e) => pick(e.target.files?.[0] ?? null)} onClick={(e) => { if (busy) e.preventDefault(); }} aria-busy={busy || undefined} invalid={Boolean(error)} />
      </Field>
      <Field htmlFor={titleId} label={t('titleLabel')}>
        <Input id={titleId} value={title} maxLength={255} onChange={(e) => { setTitle(e.target.value); setTitleTouched(true); }} readOnly={busy} aria-busy={busy || undefined} />
      </Field>
      {busy ? <ProgressBar value={progress ?? 0} label={t('fileUploading')} showValue /> : null}
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={busy} leading={<Upload aria-hidden strokeWidth={1.75} />}>{t('upload')}</Button>
      </DialogFooter>
    </form>
  );
}
