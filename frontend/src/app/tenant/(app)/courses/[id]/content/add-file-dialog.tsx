'use client';
import { Upload } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, ProgressBar, useToast } from '@/components/ui';
import type { ItemBlock, MaterialQuotaDto } from '@/lib/api/types';
import { materialErrorMessage, uploadErrorText } from '@/lib/material/errors';
import { contentTypeOf, isAllowedMaterialType, isVideoFile, titleFromFilename } from '@/lib/material/files';
import { useMaterialQuota, type MaterialActions } from '@/lib/material/hooks';
import type { PreparedVideo } from '@/lib/material/mp4';
import { DIRECT_VIDEO_TYPES, isDirectVideoFile, type UploadTask } from '@/lib/material/upload-task';
import { formatBytes } from '@/lib/utils/datetime';

export type AddFileMode = 'file' | 'video';

/** La preparación del MP4 (moov, códec, sonda; camino S3) y la lectura de la duración (servicio de vídeo) se descargan al elegir un vídeo, no con el diálogo. */
const loadVideoPrep = () => import('@/lib/material/mp4');

/** Lo que ofrece el selector en modo vídeo: por S3 solo los formatos directos (ADR-0028); con Bunny, cualquier vídeo. */
const S3_VIDEO_ACCEPT = [...DIRECT_VIDEO_TYPES, '.mp4', '.webm'].join(',');

/** `mode="video"` es la entrada «Vídeo» del menú: mismo diálogo, con el selector y los textos de vídeo desde el principio. */
/** `block`: apartado donde se crea (el del menú «Agregar» que lo abrió); ausente = el que decide el backend. */
export function AddFileDialog({ open, onOpenChange, courseId, sectionId, block, actions, onCloseAutoFocus, mode = 'file' }: { open: boolean; onOpenChange: (open: boolean) => void; courseId: string; sectionId: string; block?: ItemBlock; actions: MaterialActions; onCloseAutoFocus?: (e: Event) => void; mode?: AddFileMode }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { data: quota } = useMaterialQuota(courseId, open);
  const abortRef = useRef<AbortController | null>(null);
  const [uploading, setUploading] = useState(false);
  const [video, setVideo] = useState(false);
  // Con un vídeo elegido, el máximo que importa es el de vídeo, no el de archivos.
  const description = video || mode === 'video'
    ? t(quota?.videoProvider === 'S3' ? 'fileBodyVideoS3' : 'fileBodyVideo', { max: quota ? formatBytes(quota.maxVideoBytes) : '…' })
    : t('fileBody', { max: quota ? formatBytes(quota.maxFileBytes) : '…' });
  const change = (o: boolean) => { if (!o) abortRef.current?.abort(); onOpenChange(o); };
  return (
    <Dialog open={open} onOpenChange={change}>
      <DialogContent title={t(mode === 'video' ? 'videoUploadTitle' : 'fileTitle')} description={description} closeLabel={tc('close')} onCloseAutoFocus={onCloseAutoFocus}
        // Una subida en curso no se cancela en silencio con un clic fuera o Escape; Cancelar y la X siguen abortándola a propósito.
        onInteractOutside={(e) => { if (uploading) e.preventDefault(); }} onEscapeKeyDown={(e) => { if (uploading) e.preventDefault(); }}>
        <FileForm mode={mode} sectionId={sectionId} block={block} actions={actions} quota={quota} abortRef={abortRef} onBusyChange={setUploading} onVideoChange={setVideo} onClose={() => change(false)} />
      </DialogContent>
    </Dialog>
  );
}

/** La subida de vídeo pide permiso al backend antes de enviar un byte: espera a que salga de «en cola» (subiendo o fallida). */
function started(task: UploadTask): Promise<UploadTask> {
  return new Promise((resolve) => {
    if (task.state !== 'queued') { resolve(task); return; }
    const off = task.subscribe((t) => { if (t.state !== 'queued') { off(); resolve(t); } });
  });
}

function FileForm({ mode, sectionId, block, actions, quota, abortRef, onBusyChange, onVideoChange, onClose }: { mode: AddFileMode; sectionId: string; block?: ItemBlock; actions: MaterialActions; quota: MaterialQuotaDto | undefined; abortRef: { current: AbortController | null }; onBusyChange: (busy: boolean) => void; onVideoChange: (video: boolean) => void; onClose: () => void }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const fileId = useId();
  const titleId = useId();
  const [file, setFile] = useState<File | null>(null);
  const [title, setTitle] = useState('');
  const [titleTouched, setTitleTouched] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [starting, setStarting] = useState(false);
  const [preparing, setPreparing] = useState(false);
  const isVideo = file ? isVideoFile(file) : false;

  /** Comprobación antes de subir (spec §6: «comprobación antes de subir»; §7 para el vídeo); el backend vuelve a comprobarlo todo. */
  const problem = (f: File): string | null => {
    if (isVideoFile(f)) {
      // Camino S3 (ADR-0028): solo MP4/WebM. Con Bunny (permiso de la institución) se aceptan los demás formatos.
      if (quota?.videoProvider === 'S3' && !isDirectVideoFile(f)) return t('videoFormatUnsupported');
      if (quota && f.size > quota.maxVideoBytes) return t('videoTooLarge', { max: formatBytes(quota.maxVideoBytes) });
      if (quota && quota.videoBytesUsed + f.size > quota.videoBytesLimit) {
        return t('videoQuotaExceeded', { available: formatBytes(Math.max(0, quota.videoBytesLimit - quota.videoBytesUsed)) });
      }
      return null;
    }
    if (mode === 'video') return t('videoFileRequired');
    if (!isAllowedMaterialType(contentTypeOf(f))) return t('fileTypeInvalid');
    if (quota && f.size > quota.maxFileBytes) return t('fileTooLarge', { max: formatBytes(quota.maxFileBytes) });
    if (quota && quota.fileBytesUsed + f.size > quota.fileBytesLimit) {
      return t('quotaExceeded', { available: formatBytes(Math.max(0, quota.fileBytesLimit - quota.fileBytesUsed)) });
    }
    return null;
  };

  const pick = (f: File | null) => {
    setFile(f);
    setNotice(null);
    setError(f ? problem(f) : null);
    // No se pisa un título que la persona ya escribió.
    if (f && !titleTouched) setTitle(titleFromFilename(f.name));
    if (f && isVideoFile(f) && (quota?.videoProvider === 'S3' || quota?.videoProvider === 'VIDEO_SERVICE')) void loadVideoPrep().catch(() => undefined);   // adelanta la descarga
  };

  /**
   * El vídeo va directo a Bunny (TUS) o a S3 (PUT) y sigue subiendo con el diálogo cerrado; su progreso se ve en la fila del ítem.
   * En el camino S3 se prepara antes en el navegador (spec 2026-10-14 preparación): `moov` al principio, códec, bitrate y duración.
   * Con el servicio de vídeo no hay preparación (transcodifica cualquier formato): solo se lee la duración, si el navegador la sabe.
   */
  const submitVideo = async (f: File) => {
    const controller = new AbortController();
    abortRef.current = controller;                            // Cancelar o la X mientras se prepara o se pide permiso: no se sube nada
    let upload = f;
    let durationSeconds: number | undefined;
    let description: string | undefined;
    const s3 = quota?.videoProvider === 'S3';
    const service = quota?.videoProvider === 'VIDEO_SERVICE';
    if (service) {
      setPreparing(true);
      try {
        durationSeconds = await (await loadVideoPrep()).readDuration(f);
      } catch {
        durationSeconds = undefined;                          // mejor esfuerzo: sin duración también se sube
      } finally {
        setPreparing(false);
      }
      if (controller.signal.aborted) return;
    }
    if (s3) {
      setPreparing(true);
      let prepared: PreparedVideo;
      try {
        prepared = await (await loadVideoPrep()).prepareVideoUpload(f);
      } catch {
        prepared = { file: f, warnings: [], remuxed: false };   // la preparación nunca impide subir
      } finally {
        setPreparing(false);
      }
      if (controller.signal.aborted) return;
      if (prepared.blocker) { setError(t('videoCodecUnsupported')); return; }
      upload = prepared.file;
      durationSeconds = prepared.durationSeconds;
      if (prepared.warnings.includes('highBitrate') && durationSeconds) description = t('videoBitrateHigh', { perMinute: formatBytes((upload.size / durationSeconds) * 60) });
      else if (prepared.warnings.includes('slowStart')) description = t('videoSlowStart');
      else if (prepared.remuxed) description = t('videoOptimized');
    }
    setStarting(true);
    const task = await started(s3 || service ? actions.uploadVideo(sectionId, upload, title, { durationSeconds, block }) : actions.uploadVideo(sectionId, f, title, { block }));
    setStarting(false);
    if (controller.signal.aborted) { task.cancel(); return; }
    if (task.state === 'failed') {
      task.cancel();                                          // fuera del registro de subidas (y sin ítem a medio crear)
      if (task.error === 'MEDIA_NOT_CONFIGURED') setNotice(t('videoUnavailable'));
      else setError(uploadErrorText(task.error, t));
      return;
    }
    // El diálogo se cierra al arrancar la subida: el aviso (bitrate, arranque lento) o la confirmación del reordenado van en el toast.
    toast({ title: t('videoUploadStarted'), description, tone: description && !description.startsWith(t('videoOptimized')) ? 'info' : 'success' });
    onClose();
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!file) { setError(t(mode === 'video' ? 'videoFileRequired' : 'fileRequired')); return; }
    const p = problem(file);
    if (p) { setError(p); return; }
    setError(null);
    setNotice(null);
    if (isVideoFile(file)) { await submitVideo(file); return; }
    const controller = new AbortController();
    abortRef.current = controller;
    setProgress(0);
    setError(null);
    try {
      await actions.uploadFile(sectionId, file, { title, onProgress: setProgress, signal: controller.signal, block });
      toast({ title: t('created'), tone: 'success' });
      onClose();
    } catch (err) {
      setProgress(null);
      if ((err as Error).name !== 'AbortError') setError(materialErrorMessage(err, t, t('uploadFailed')));
    }
  };

  const busy = progress !== null || starting || preparing;
  useEffect(() => { onBusyChange(busy); return () => onBusyChange(false); }, [busy, onBusyChange]);
  useEffect(() => { onVideoChange(isVideo); return () => onVideoChange(false); }, [isVideo, onVideoChange]);
  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {notice ? <Alert tone="info">{notice}</Alert> : null}
      <Field htmlFor={fileId} label={t(mode === 'video' ? 'videoLabel' : 'fileLabel')} error={error ?? undefined} required requiredLabel={tc('required')}
        help={isVideo && !error && !notice ? t('fileVideoReady') : undefined}>
        <Input id={fileId} type="file" accept={mode === 'video' ? (quota?.videoProvider === 'S3' ? S3_VIDEO_ACCEPT : 'video/*') : undefined} onChange={(e) => pick(e.target.files?.[0] ?? null)} onClick={(e) => { if (busy) e.preventDefault(); }} aria-busy={busy || undefined} invalid={Boolean(error)} />
      </Field>
      <Field htmlFor={titleId} label={t('titleLabel')}>
        <Input id={titleId} value={title} maxLength={255} onChange={(e) => { setTitle(e.target.value); setTitleTouched(true); }} readOnly={busy} aria-busy={busy || undefined} />
      </Field>
      {progress !== null ? <ProgressBar value={progress} label={t('fileUploading')} showValue /> : null}
      {preparing ? <p role="status" className="text-sm text-fg-muted">{t('videoPreparing')}</p> : null}
      <DialogFooter className="mt-0">
        <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
        <Button type="submit" loading={busy} leading={<Upload aria-hidden strokeWidth={1.75} />}>{t('upload')}</Button>
      </DialogFooter>
    </form>
  );
}
