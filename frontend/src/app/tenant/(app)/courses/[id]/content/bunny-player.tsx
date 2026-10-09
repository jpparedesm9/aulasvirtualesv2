'use client';
import { useTranslations } from 'next-intl';
import { Alert, Skeleton, VideoFrame } from '@/components/ui';
import { isHttpsUrl } from '@/components/ui/video-frame';
import type { VideoStatus } from '@/lib/api/types';
import { isApiError } from '@/lib/api/problem';
import { materialErrorMessage } from '@/lib/material/errors';
import { usePlayback } from '@/lib/material/playback';

/**
 * Reproductor de Bunny: solo pide la URL firmada si el vídeo está listo. `usePlayback` fija la URL al montar (el paso del tiempo
 * no la sustituye), así que nunca se desmonta un reproductor en marcha ni se monta uno con una URL a punto de caducar.
 */
export function BunnyPlayer({ itemId, title, status }: { itemId: string; title: string; status: VideoStatus }) {
  const t = useTranslations('material');
  const ready = status === 'READY';
  const { data, error, isError } = usePlayback(itemId, ready);
  if (status === 'FAILED') return <Alert tone="danger">{t('videoFailedBody')}</Alert>;
  if (!ready) return <Alert tone="info">{t('videoProcessing')}</Alert>;
  if (isError) {
    // 409 (VIDEO_NOT_READY, MEDIA_NOT_CONFIGURED…) tiene mensaje propio; 404 y el resto, el genérico del reproductor.
    const known = isApiError(error) && error.status === 409;
    return <Alert tone="danger">{known ? materialErrorMessage(error, t, t('videoPlaybackError')) : t('videoPlaybackError')}</Alert>;
  }
  if (!data) return <Skeleton variant="rect" className="aspect-video w-full rounded-xl" />;
  if (!data.embedUrl || !isHttpsUrl(data.embedUrl)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
  return <VideoFrame src={data.embedUrl} title={t('videoTitle', { title })} />;
}
