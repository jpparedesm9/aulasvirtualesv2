'use client';
import { useTranslations } from 'next-intl';
import { useCallback, useEffect, useImperativeHandle, useMemo, useRef, useState, type ReactNode, type Ref } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { Alert, ClickToLoad, NativeVideo, Skeleton, VideoFrame } from '@/components/ui';
import { isHttpUrl, type NativeVideoControl } from '@/components/ui/native-video';
import { isHttpsUrl } from '@/components/ui/video-frame';
import type { MaterialItemDto, MediaProvider, VideoStatus } from '@/lib/api/types';
import { isApiError } from '@/lib/api/problem';
import { materialErrorMessage } from '@/lib/material/errors';
import { createIframeVideoControl, type IframeVideoControl } from '@/lib/material/iframe-video-control';
import { sendPlaybackReport, usePlayback } from '@/lib/material/playback';
import { useCourseProgress, useProgressBeacon } from '@/lib/progress/hooks';
import { useIframeProgress } from '@/lib/progress/use-iframe-progress';
import { DockedPlayer } from './docked-player';
import { TranscribeButton } from './item-meta';
import { LazyVideoKnowledgePanel } from './lazy-video-knowledge-panel';
import { LazyVideoCommentsPanel } from './video-comments/lazy';

/**
 * Reproductor de un vídeo alojado (Bunny: iframe firmado de 15 min; S3: <video> nativo con URL de 1 h; servicio de vídeo: iframe con
 * token de 2 h que se renueva sin recargar): solo pide la URL firmada si el vídeo está listo (el servicio de vídeo, también mientras procesa). `usePlayback` fija la URL al montar (el paso del tiempo
 * no la sustituye), así que nunca se desmonta un reproductor en marcha ni se monta uno con una URL a punto de caducar.
 */
export interface VideoPlayerProps {
  itemId: string; title: string; status: VideoStatus;
  /** Proveedor del vídeo: con `VIDEO_SERVICE` también se reproduce en `PROCESSING` (el embed sirve el original mientras procesa). */
  provider?: MediaProvider;
  /** Con S3 (<video> nativo) o el servicio de vídeo (iframe por postMessage); con el iframe de Bunny no hay control y se ignora. */
  controlRef?: Ref<NativeVideoControl>;
  initialTime?: number;
  /** Duración conocida (s), para no reanudar al final del vídeo. */
  durationSeconds?: number | null;
  /** Con el curso, un vídeo S3 o del servicio de vídeo (este solo en `READY`) muestra bajo el reproductor el panel «Comentarios del vídeo» (si el servidor tiene espacio para él). Sin curso (p. ej. la vista previa del editor) no hay panel. */
  courseId?: string;
  /** El vídeo tiene transcripción y resumen (`video.hasKnowledge`): con curso y en `READY`, el panel de conocimiento va bajo el reproductor. */
  hasKnowledge?: boolean;
  /** Quien edita el curso: el panel ofrece «Descargar Markdown». */
  canEdit?: boolean;
  /** El ítem del curso: con `canEdit` y sin conocimiento, bajo el reproductor van «Transcribir» / «Transcribiendo…». */
  item?: MaterialItemDto;
}

const RESUME_END_MARGIN = 5;

/** `&start=<s>` del embed del servicio de vídeo, solo si hay posición que reanudar. */
function withStart(embedUrl: string, start: number | undefined): string {
  return start && start > 0 ? `${embedUrl}${embedUrl.includes('?') ? '&' : '?'}start=${Math.floor(start)}` : embedUrl;
}

const sameOrigin = (url: string, origin: string | null | undefined) => {
  try { return !!origin && new URL(url).origin === origin; } catch { return false; }
};

export function VideoPlayer({ itemId, title, status, provider, controlRef, initialTime, durationSeconds, courseId, hasKnowledge = false, canEdit = false, item }: VideoPlayerProps) {
  const t = useTranslations('material');
  const tds = useTranslations('common.dataSaver');
  // Con el ahorro de datos el iframe espera al clic. Se decide una sola vez al montar: cambiar el interruptor no desmonta un reproductor en marcha.
  const { active } = useDataSaver();
  const [saver] = useState(() => active);
  const gate = (frame: ReactNode) => (saver
    ? <ClickToLoad label={tds('loadVideo')} title={t('videoTitle', { title })} className="aspect-video w-full">{frame}</ClickToLoad>
    : frame);
  // El control del <video> llega por ref; el panel (y quien pase `controlRef`) reciben un objeto estable que lo delega, sin depender de cuándo se monta cada uno.
  // Con el servicio de vídeo, el control es el del iframe (`service`), que se fija al conocer el origen de entrega.
  const inner = useRef<NativeVideoControl>(null);
  const service = useRef<IframeVideoControl | null>(null);
  const control = useMemo<NativeVideoControl>(() => ({
    currentTime: () => (service.current ?? inner.current)?.currentTime() ?? 0,
    seek: (seconds, play) => (service.current ?? inner.current)?.seek(seconds, play),
    pause: () => (service.current ?? inner.current)?.pause(),
  }), []);
  useImperativeHandle(controlRef, () => control, [control]);
  const playableWhileProcessing = provider === 'VIDEO_SERVICE' && status === 'PROCESSING';
  const ready = status === 'READY' || playableWhileProcessing;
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
  const vs = data?.type === 'iframe' && data.protocol === 'video-service' ? data : undefined;
  const playerOrigin = vs?.playerOrigin ?? null;
  // Servicio de vídeo: los `timeupdate` alimentan siempre el control (comentarios) y el latido solo si se mide el progreso.
  // El vídeo «ha empezado» con el primer tick: solo entonces el mini reproductor puede acoplarse al leer bajo él.
  const [startedItem, setStartedItem] = useState<string>();
  const started = startedItem === itemId;
  const vsBeacon = useMemo(() => ({
    onTick: (time: number, duration?: number) => { setStartedItem(itemId); service.current?.onTimeupdate(time); if (tracked) beacon.onTick(time, duration); },
    onStop: (time?: number) => { if (tracked) beacon.onStop(time); },
  }), [beacon, tracked, itemId]);
  // Token caducado a mitad de clase: se pide otra reproducción y su `base` va al iframe con `setSource`, sin recargarlo ni perder el segundo.
  const onTokenExpired = useCallback((currentTime: number) => {
    void reload().then((next) => { if (next?.base) service.current?.setSource(next.base, currentTime); });
  }, [reload]);
  const frame = useIframeProgress(vs ? 'video-service' : 'bunny', embedUrl ?? undefined, vs ? vsBeacon : beacon, vs ? true : tracked, { playerOrigin, onTokenExpired });
  const iframeControl = useMemo(() => (playerOrigin ? createIframeVideoControl(frame.iframeRef, playerOrigin) : null), [frame.iframeRef, playerOrigin]);
  useEffect(() => { service.current = iframeControl; }, [iframeControl]);
  // El `src` del iframe se fija una vez (con la posición de reanudación ya conocida): una renovación trae otro `embedUrl` y no debe recargarlo.
  const [frameSrc, setFrameSrc] = useState<string>();
  if (!frameSrc && vs?.embedUrl && !waitingProgress && isHttpsUrl(vs.embedUrl) && sameOrigin(vs.embedUrl, playerOrigin)) setFrameSrc(withStart(vs.embedUrl, start));
  // Conocimiento (transcripción, capítulos…): solo si existe; el panel no pinta nada si el servidor responde 404.
  const knowledge = courseId && hasKnowledge && status === 'READY' ? <LazyVideoKnowledgePanel itemId={itemId} title={title} control={control} canEdit={canEdit} courseId={courseId} /> : null;
  const transcribe = courseId && canEdit && item?.video?.provider === 'VIDEO_SERVICE' && item.video.status === 'READY' && !hasKnowledge ? <div><TranscribeButton courseId={courseId} item={item} /></div> : null;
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
        <DockedPlayer started={started} control={control}>
        <NativeVideo key={itemId} src={data.url} title={t('videoTitle', { title })} unsupportedLabel={t('videoCannotPlay')} failedLabel={t('videoPlaybackError')} onExpired={() => { void reload(); }} controlRef={inner} initialTime={start} preload={saver ? 'none' : 'metadata'}
          onPlayback={(e) => {
            // El informe no depende de `tracked`: también la vista previa del docente reproduce desde el borde y cuenta.
            if (e.type === 'report') void sendPlaybackReport(itemId, { startupMs: e.startupMs, stalls: e.stalls, playedSeconds: e.playedSeconds });
            else if (e.type === 'tick') { setStartedItem(itemId); beacon.onTick(e.time, e.duration); }
            else beacon.onStop(e.time);
          }} />
        </DockedPlayer>
        {knowledge}
        {courseId ? <LazyVideoCommentsPanel courseId={courseId} itemId={itemId} control={control} /> : null}
      </div>
    );
  }
  if (vs) {
    if (!vs.embedUrl || !isHttpsUrl(vs.embedUrl) || !sameOrigin(vs.embedUrl, playerOrigin)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
    if (!frameSrc) return <Skeleton variant="rect" className="aspect-video w-full rounded-xl" />;
    return (
      <div className="grid gap-8">
        <div className="grid gap-3">
          {playableWhileProcessing ? <Alert tone="info">{t('videoProcessingPlayable')}</Alert> : null}
          <DockedPlayer started={started} control={control}>
            {gate(<VideoFrame src={frameSrc} title={t('videoTitle', { title })} allow="fullscreen; autoplay" iframeRef={frame.iframeRef} onLoad={frame.onLoad} />)}
          </DockedPlayer>
        </div>
        {knowledge ?? transcribe}
        {/* Comentarios solo en READY: mientras procesa la duración aún no es fiable para anclarlos. */}
        {courseId && status === 'READY' ? <LazyVideoCommentsPanel courseId={courseId} itemId={itemId} control={control} /> : null}
      </div>
    );
  }
  if (!data.embedUrl || !isHttpsUrl(data.embedUrl)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
  return gate(<VideoFrame src={data.embedUrl} title={t('videoTitle', { title })} iframeRef={frame.iframeRef} onLoad={frame.onLoad} />);
}
