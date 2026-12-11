'use client';
import { useTranslations } from 'next-intl';
import { Badge, UploadRow } from '@/components/ui';
import type { VideoStatus } from '@/lib/api/types';
import { uploadErrorText } from '@/lib/material/errors';
import type { UploadState, UploadTask } from '@/lib/material/upload-task';
import { useUploadTaskState } from '@/lib/material/video-uploads';

const TONE: Record<VideoStatus, 'neutral' | 'info' | 'success' | 'danger'> = { CREATED: 'neutral', UPLOADING: 'info', PROCESSING: 'info', READY: 'success', FAILED: 'danger' };

/** Video status in the editor row; nothing once it is ready. */
export function VideoStatusBadge({ status }: { status: VideoStatus }) {
  const t = useTranslations('material');
  if (status === 'READY') return null;
  return <Badge tone={TONE[status]}>{t(`video${status}`)}</Badge>;
}

const STATE_KEY: Record<UploadState, string> = {
  queued: 'uploadQueued', uploading: 'uploadUploading', processing: 'uploadProcessing',
  done: 'uploadDone', failed: 'uploadFailedState', canceled: 'uploadCanceled',
};

/**
 * Active upload of an item: a bar with retry/cancel (a single PUT, so there is no pause) and, once the video is in the video service,
 * «Descartar» (it stops following the processing without deleting anything). The full floating tray arrives in phase 3.
 */
export function ItemUpload({ task, title, onDismissed }: { task: UploadTask; title: string; /** The button disappears after «Descartar»: the caller moves the focus. */ onDismissed?: () => void }) {
  const t = useTranslations('material');
  const snap = useUploadTaskState(task);
  if (!snap) return null;
  // In `processing` the only possible notice is PROCESSING_TIMEOUT («still processing, reload later»); in `uploading`,
  // WAITING_CONNECTION (the connection dropped: the upload is checked when it returns, it is not an error).
  const notice = (snap.state === 'processing' || snap.state === 'uploading') && snap.error;
  const error = snap.state === 'failed' || notice ? uploadErrorText(snap.error, t) : undefined;
  return (
    <UploadRow name={task.file.name} state={snap.state} progress={snap.progress} error={error}
      labels={{ state: t(STATE_KEY[snap.state]), progress: t('uploadProgress', { title }), pause: '', resume: '', // no pause: an upload can only be canceled or retried
        retry: t('uploadRetry', { title }), cancel: t('uploadCancel', { title }), dismiss: t('uploadDismiss', { title }) }}
      onRetry={() => task.retry()} onCancel={() => task.cancel()} onDismiss={() => { task.cancel(); onDismissed?.(); }} />
  );
}
