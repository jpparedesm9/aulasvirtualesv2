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

/** The MP4 preparation (moov, codec, probe; S3 path) and the duration reading (video service) are downloaded when a video is picked, not with the dialog. */
const loadVideoPrep = () => import('@/lib/material/mp4');

/** What the picker offers in video mode: with S3 only the direct formats (ADR-0028); with the video service, any video. */
const S3_VIDEO_ACCEPT = [...DIRECT_VIDEO_TYPES, '.mp4', '.webm'].join(',');

/** `mode="video"` is the «Vídeo» menu entry: same dialog, with the video picker and texts from the start. */
/** `block`: where the item is created (that of the «Agregar» menu that opened it); absent = the backend decides. */
export function AddFileDialog({ open, onOpenChange, courseId, sectionId, block, actions, onCloseAutoFocus, mode = 'file' }: { open: boolean; onOpenChange: (open: boolean) => void; courseId: string; sectionId: string; block?: ItemBlock; actions: MaterialActions; onCloseAutoFocus?: (e: Event) => void; mode?: AddFileMode }) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { data: quota } = useMaterialQuota(courseId, open);
  const abortRef = useRef<AbortController | null>(null);
  const [uploading, setUploading] = useState(false);
  const [video, setVideo] = useState(false);
  // With a video picked, the maximum that matters is the video one, not the file one.
  const description = video || mode === 'video'
    ? t(quota?.videoProvider === 'S3' ? 'fileBodyVideoS3' : 'fileBodyVideo', { max: quota ? formatBytes(quota.maxVideoBytes) : '…' })
    : t('fileBody', { max: quota ? formatBytes(quota.maxFileBytes) : '…' });
  const change = (o: boolean) => { if (!o) abortRef.current?.abort(); onOpenChange(o); };
  return (
    <Dialog open={open} onOpenChange={change}>
      <DialogContent title={t(mode === 'video' ? 'videoUploadTitle' : 'fileTitle')} description={description} closeLabel={tc('close')} onCloseAutoFocus={onCloseAutoFocus}
        // An upload in progress is not silently canceled by an outside click or Escape; Cancel and the X still abort it on purpose.
        onInteractOutside={(e) => { if (uploading) e.preventDefault(); }} onEscapeKeyDown={(e) => { if (uploading) e.preventDefault(); }}>
        <FileForm mode={mode} sectionId={sectionId} block={block} actions={actions} quota={quota} abortRef={abortRef} onBusyChange={setUploading} onVideoChange={setVideo} onClose={() => change(false)} />
      </DialogContent>
    </Dialog>
  );
}

/** A video upload asks the backend for permission before sending a byte: waits until it leaves «queued» (uploading or failed). */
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

  /** Check before uploading (spec §6; §7 for video); the backend checks everything again. */
  const problem = (f: File): string | null => {
    if (isVideoFile(f)) {
      // S3 path (ADR-0028): MP4/WebM only. The video service accepts the other formats.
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
    // A title the person already typed is not overwritten.
    if (f && !titleTouched) setTitle(titleFromFilename(f.name));
    if (f && isVideoFile(f) && (quota?.videoProvider === 'S3' || quota?.videoProvider === 'VIDEO_SERVICE')) void loadVideoPrep().catch(() => undefined);   // starts the download early
  };

  /**
   * The video goes straight to storage (PUT) and keeps uploading with the dialog closed; its progress shows in the item row.
   * On the S3 path it is first prepared in the browser (spec 2026-10-14 preparation): `moov` at the start, codec, bitrate and duration.
   * With the video service there is no preparation (it transcodes any format): only the duration is read, if the browser knows it.
   */
  const submitVideo = async (f: File) => {
    const controller = new AbortController();
    abortRef.current = controller;                            // Cancel or the X while preparing or asking permission: nothing is uploaded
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
        durationSeconds = undefined;                          // best effort: it also uploads without a duration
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
        prepared = { file: f, warnings: [], remuxed: false };   // preparation never prevents the upload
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
      task.cancel();                                          // out of the upload registry (and no half-created item)
      if (task.error === 'MEDIA_NOT_CONFIGURED') setNotice(t('videoUnavailable'));
      else setError(uploadErrorText(task.error, t));
      return;
    }
    // The dialog closes when the upload starts: the warning (bitrate, slow start) or the reordering confirmation go in the toast.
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
