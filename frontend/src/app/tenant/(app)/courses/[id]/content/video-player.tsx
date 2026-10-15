'use client';
import { useTranslations } from 'next-intl';
import { useImperativeHandle, useMemo, useRef, type Ref } from 'react';
import { Alert, NativeVideo, Skeleton, VideoFrame } from '@/components/ui';
import { isHttpUrl, type NativeVideoControl } from '@/components/ui/native-video';
import { isHttpsUrl } from '@/components/ui/video-frame';
import type { VideoStatus } from '@/lib/api/types';
import { isApiError } from '@/lib/api/problem';
import { materialErrorMessage } from '@/lib/material/errors';
import { sendPlaybackReport, usePlayback } from '@/lib/material/playback';
import { useCourseProgress, useProgressBeacon } from '@/lib/progress/hooks';
import { useIframeProgress } from '@/lib/progress/use-iframe-progress';
import { LazyVideoCommentsPanel } from './video-comments/lazy';

/**
 * Reproductor de un vídeo alojado (Bunny: iframe firmado de 15 min; S3: <video> nativo con URL de 1 h): solo pide la URL firmada si el vídeo está listo. `usePlayback` fija la URL al montar (el paso del tiempo
 * no la sustituye), así que nunca se desmonta un reproductor en marcha ni se monta uno con una URL a punto de caducar.
 */
export interface VideoPlayerProps {
  itemId: string; title: string; status: VideoStatus;
  /** Solo con proveedor S3 (<video> nativo); con el iframe de Bunny no hay control y se ignora. */
  controlRef?: Ref<NativeVideoControl>;
  initialTime?: number;
  /** Duración conocida (s), para no reanudar al final del vídeo. */
  durationSeconds?: number | null;
  /** Con el curso, un vídeo S3 muestra bajo el reproductor el panel «Comentarios del vídeo» (si el servidor tiene espacio para él). Sin curso (p. ej. la vista previa del editor) no hay panel. */
  courseId?: string;
}

const RESUME_END_MARGIN = 5;

export function VideoPlayer({ itemId, title, status, controlRef, initialTime, durationSeconds, courseId }: VideoPlayerProps) {
  const t = useTranslations('material');
  // El control del <video> llega por ref; el panel (y quien pase `controlRef`) reciben un objeto estable que lo delega, sin depender de cuándo se monta cada uno.
  const inner = useRef<NativeVideoControl>(null);
  const control = useMemo<NativeVideoControl>(() => ({
    currentTime: () => inner.current?.currentTime() ?? 0,
    seek: (seconds, play) => inner.current?.seek(seconds, play),
    pause: () => inner.current?.pause(),
  }), []);
  useImperativeHandle(controlRef, () => control, [control]);
  const ready = status === 'READY';
  const { data, error, isError, reload } = usePlayback(itemId, ready);
  // Progreso del estudiante: solo se mide si el servidor lo indica (`tracked`); quien edita no genera ninguna petición extra.
  const progress = useCourseProgress(courseId, !!courseId);
  const tracked = progress.data?.tracked === true;
  const beacon = useProgressBeacon(courseId, itemId, tracked);
  const mine = progress.data?.items?.find((i) => i.itemId === itemId);
  // Reanudar solo si hay algo que reanudar: no al final (posición a menos de 5 s de la duración conocida) ni en un vídeo ya completado.
  const resumeAt = mine?.position;
  const nearEnd = mine?.completed === true || (!!durationSeconds && resumeAt !== undefined && resumeAt >= durationSeconds - RESUME_END_MARGIN);
  const start = initialTime ?? (resumeAt && resumeAt > 5 && !nearEnd ? resumeAt : undefined);
  // La posición inicial se aplica una sola vez (al primer `loadedmetadata`): con curso se espera a saber el progreso; un error no bloquea la reproducción.
  const waitingProgress = !!courseId && progress.isPending;
  const embedUrl = data && data.type !== 'file' ? data.embedUrl : undefined;
  const frame = useIframeProgress('bunny', embedUrl ?? undefined, beacon, tracked);
  if (status === 'FAILED') return <Alert tone="danger">{t('videoFailedBody')}</Alert>;
  if (!ready) return <Alert tone="info">{t('videoProcessing')}</Alert>;
  if (isError) {
    // 409 (VIDEO_NOT_READY, MEDIA_NOT_CONFIGURED…) tiene mensaje propio; 404 y el resto, el genérico del reproductor.
    const known = isApiError(error) && error.status === 409;
    return <Alert tone="danger">{known ? materialErrorMessage(error, t, t('videoPlaybackError')) : t('videoPlaybackError')}</Alert>;
  }
  if (!data) return <Skeleton variant="rect" className="aspect-video w-full rounded-xl" />;
  if (data.type === 'file') {
    // S3 (ADR-0028): vídeo nativo con URL de 1 h; si caduca a mitad, se pide otra y se reanuda en el mismo segundo.
    if (!data.url || !isHttpUrl(data.url)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
    if (waitingProgress) return <Skeleton variant="rect" className="aspect-video w-full rounded-xl" />;
    return (
      <div className="grid gap-8">
        <NativeVideo key={itemId} src={data.url} title={t('videoTitle', { title })} unsupportedLabel={t('videoCannotPlay')} failedLabel={t('videoPlaybackError')} onExpired={() => { void reload(); }} controlRef={inner} initialTime={start}
          onPlayback={(e) => {
            // El informe no depende de `tracked`: también la vista previa del docente reproduce desde el borde y cuenta.
            if (e.type === 'report') void sendPlaybackReport(itemId, { startupMs: e.startupMs, stalls: e.stalls, playedSeconds: e.playedSeconds });
            else if (e.type === 'tick') beacon.onTick(e.time, e.duration);
            else beacon.onStop(e.time);
          }} />
        {courseId ? <LazyVideoCommentsPanel courseId={courseId} itemId={itemId} control={control} /> : null}
      </div>
    );
  }
  if (!data.embedUrl || !isHttpsUrl(data.embedUrl)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
  return <VideoFrame src={data.embedUrl} title={t('videoTitle', { title })} iframeRef={frame.iframeRef} onLoad={frame.onLoad} />;
}
