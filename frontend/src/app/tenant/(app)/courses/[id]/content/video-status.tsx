'use client';
import { useTranslations } from 'next-intl';
import { Badge, UploadRow } from '@/components/ui';
import type { VideoStatus } from '@/lib/api/types';
import { uploadErrorText } from '@/lib/material/errors';
import type { UploadState, UploadTask } from '@/lib/material/upload-task';
import { useUploadTaskState } from '@/lib/material/video-uploads';

const TONE: Record<VideoStatus, 'neutral' | 'info' | 'success' | 'danger'> = { CREATED: 'neutral', UPLOADING: 'info', PROCESSING: 'info', READY: 'success', FAILED: 'danger' };

/** Estado del vídeo de Bunny en la fila del editor; nada cuando ya está listo. */
export function VideoStatusBadge({ status }: { status: VideoStatus }) {
  const t = useTranslations('material');
  if (status === 'READY') return null;
  return <Badge tone={TONE[status]}>{t(`video${status}`)}</Badge>;
}

const STATE_KEY: Record<UploadState, string> = {
  queued: 'uploadQueued', uploading: 'uploadUploading', paused: 'uploadPaused', processing: 'uploadProcessing',
  done: 'uploadDone', failed: 'uploadFailedState', canceled: 'uploadCanceled',
};

/**
 * Subida activa de un ítem: barra con pausar/reanudar/reintentar/cancelar (en S3, un único PUT, no hay pausa) y, ya en Bunny, «Descartar» (deja de seguir
 * el procesamiento sin borrar nada). La bandeja flotante completa llega en la fase 3.
 */
export function ItemUpload({ task, title, onDismissed }: { task: UploadTask; title: string; /** Tras «Descartar» el botón desaparece: quien lo usa recoloca el foco. */ onDismissed?: () => void }) {
  const t = useTranslations('material');
  const snap = useUploadTaskState(task);
  if (!snap) return null;
  // En `processing` el único aviso posible es PROCESSING_TIMEOUT («sigue procesándose, recarga más tarde»); en `uploading`,
  // WAITING_CONNECTION (la conexión se cortó: la subida se verifica al volver, no es un error).
  const notice = (snap.state === 'processing' || snap.state === 'uploading') && snap.error;
  const error = snap.state === 'failed' || notice ? uploadErrorText(snap.error, t) : undefined;
  return (
    <UploadRow name={task.file.name} state={snap.state} progress={snap.progress} error={error}
      labels={{ state: t(STATE_KEY[snap.state]), progress: t('uploadProgress', { title }), pause: t('uploadPause', { title }),
        resume: t('uploadResume', { title }), retry: t('uploadRetry', { title }), cancel: t('uploadCancel', { title }), dismiss: t('uploadDismiss', { title }) }}
      onPause={task.resumable === false ? undefined : () => task.pause()} onResume={task.resumable === false ? undefined : () => task.resume()} onRetry={() => task.retry()} onCancel={() => task.cancel()} onDismiss={() => { task.cancel(); onDismissed?.(); }} />
  );
}
