'use client';
import { Upload } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, ProgressBar, useToast } from '@/components/ui';
import type { ItemBlock } from '@/lib/api/types';
import { titleFromFilename } from '@/lib/material/files';
import { useMaterialQuota } from '@/lib/material/hooks';
import { scormErrorMessage } from '@/lib/scorm/errors';
import { useCreateScorm } from '@/lib/scorm/hooks';
import { SETTINGS_LIMITS } from '@/lib/scorm/settings-form';
import { packageProblem, uploadScormPackage } from '@/lib/scorm/upload';
import { formatBytes } from '@/lib/utils/datetime';

export interface AddScormDialogProps {
  open: boolean; onOpenChange: (open: boolean) => void; courseId: string; sectionId: string;
  /** El apartado desde cuyo menú se abrió; ausente: lo decide el servidor («Recursos de aprendizaje»). */
  block?: ItemBlock;
  onCloseAutoFocus?: (e: Event) => void;
}

const ACCEPT = '.zip,application/zip,application/x-zip-compressed';

/** «Paquete SCORM» del menú «Agregar»: crea la actividad en borrador con su título y sube el `.zip` con progreso (spec §10). */
export function AddScormDialog({ open, onOpenChange, courseId, sectionId, block, onCloseAutoFocus }: AddScormDialogProps) {
  const t = useTranslations('scorm.add');
  const tc = useTranslations('common');
  const { data: quota } = useMaterialQuota(courseId, open);
  const abortRef = useRef<AbortController | null>(null);
  const [uploading, setUploading] = useState(false);
  const change = (o: boolean) => { if (!o) abortRef.current?.abort(); onOpenChange(o); };
  return (
    <Dialog open={open} onOpenChange={change}>
      <DialogContent title={t('title')} description={t('body')} closeLabel={tc('close')} onCloseAutoFocus={onCloseAutoFocus}
        // Una subida en curso no se cancela en silencio con un clic fuera o Escape; Cancelar y la X siguen abortándola a propósito.
        onInteractOutside={(e) => { if (uploading) e.preventDefault(); }} onEscapeKeyDown={(e) => { if (uploading) e.preventDefault(); }}>
        <ScormForm courseId={courseId} sectionId={sectionId} block={block} maxBytes={quota?.maxFileBytes} abortRef={abortRef} onBusyChange={setUploading} onClose={() => change(false)} />
      </DialogContent>
    </Dialog>
  );
}

function ScormForm({ courseId, sectionId, block, maxBytes, abortRef, onBusyChange, onClose }: {
  courseId: string; sectionId: string; block?: ItemBlock; maxBytes: number | undefined; abortRef: { current: AbortController | null }; onBusyChange: (busy: boolean) => void; onClose: () => void;
}) {
  const t = useTranslations('scorm.add');
  const te = useTranslations('scorm.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const create = useCreateScorm(courseId);
  const titleRef = useRef<HTMLInputElement>(null);
  const fileRef = useRef<HTMLInputElement>(null);
  const [title, setTitle] = useState('');
  const [titleTouched, setTitleTouched] = useState(false);
  const [file, setFile] = useState<File | null>(null);
  const [titleError, setTitleError] = useState<string | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  // Si la subida falla después de crear la actividad, reintentar sube a la misma (sin dejar otro borrador vacío).
  const [itemId, setItemId] = useState<string | null>(null);
  const busy = progress !== null || create.isPending;
  useEffect(() => { onBusyChange(busy); return () => onBusyChange(false); }, [busy, onBusyChange]);

  const problem = (f: File): string | null => {
    const p = packageProblem(f, maxBytes);
    return p === 'type' ? t('fileType') : p === 'size' ? t('fileTooLarge', { max: formatBytes(maxBytes) }) : null;
  };

  const pick = (f: File | null) => {
    setFile(f);
    setFormError(null);
    setFileError(f ? problem(f) : null);
    // No se pisa un título que la persona ya escribió.
    if (f && !titleTouched) setTitle(titleFromFilename(f.name));
  };

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (busy) return;
    const clean = title.trim();
    const badTitle = !clean || clean.length > SETTINGS_LIMITS.title;
    const badFile = file ? problem(file) : t('fileRequired');
    setTitleError(badTitle ? t('titleError', { max: SETTINGS_LIMITS.title }) : null);
    setFileError(badFile);
    if (badTitle) { titleRef.current?.focus(); return; }
    if (badFile || !file) { fileRef.current?.focus(); return; }
    setFormError(null);
    const controller = new AbortController();
    abortRef.current = controller;
    try {
      let id = itemId;
      if (!id) {
        id = (await create.mutateAsync({ sectionId, input: { title: clean, block } })).itemId;
        setItemId(id);
      }
      setProgress(0);
      await uploadScormPackage(courseId, id, file, { onProgress: setProgress, signal: controller.signal });
      toast({ title: t('processing'), description: t('created'), tone: 'success' });
      onClose();
    } catch (e) {
      setProgress(null);
      if ((e as Error).name !== 'AbortError') setFormError(scormErrorMessage(e, te));
    }
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor={`${uid}-title`} label={t('titleLabel')} error={titleError} required requiredLabel={tc('required')}>
        <Input ref={titleRef} id={`${uid}-title`} value={title} maxLength={SETTINGS_LIMITS.title} readOnly={busy} invalid={Boolean(titleError)}
          onChange={(e) => { setTitle(e.target.value); setTitleTouched(true); }} />
      </Field>
      <Field htmlFor={`${uid}-file`} label={t('fileLabel')} error={fileError} help={t('fileHelp', { max: maxBytes ? formatBytes(maxBytes) : '…' })} required requiredLabel={tc('required')}>
        <Input ref={fileRef} id={`${uid}-file`} type="file" accept={ACCEPT} invalid={Boolean(fileError)} aria-busy={busy || undefined}
          onChange={(e) => pick(e.target.files?.[0] ?? null)} onClick={(e) => { if (busy) e.preventDefault(); }} />
      </Field>
      {progress !== null ? <ProgressBar value={progress} label={t('uploading')} showValue /> : null}
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={busy} leading={<Upload aria-hidden strokeWidth={1.75} />}>{t('create')}</Button>
      </DialogFooter>
    </form>
  );
}
