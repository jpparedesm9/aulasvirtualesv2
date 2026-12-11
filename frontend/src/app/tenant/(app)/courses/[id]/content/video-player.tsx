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
 * Interface: VideoPlayerProps
 *
 * Player of a hosted video (S3: native <video> with a 1 h URL; video service: iframe with a 2 h token that is renewed without
 * reloading): it only asks for the signed URL if the video is ready (the video service, also while processing). `usePlayback` pins the
 * URL on mount (the passage of time does not replace it), so a running player is never unmounted and one with a URL about to expire is
 * never mounted.
 */
export interface VideoPlayerProps {
  itemId: string; title: string; status: VideoStatus;
  /** Video provider: with `VIDEO_SERVICE` it also plays in `PROCESSING` (the embed serves the original while processing). */
  provider?: MediaProvider;
  /** With S3 (native <video>) or the video service (iframe via postMessage). */
  controlRef?: Ref<NativeVideoControl>;
  initialTime?: number;
  /** Known duration (s), to avoid resuming at the end of the video. */
  durationSeconds?: number | null;
  /** With the course, an S3 or video-service video (the latter only in `READY`) shows the «Comentarios del vídeo» panel under the player (if the server has a space for it). Without a course (e.g. the editor preview) there is no panel. */
  courseId?: string;
  /** The video has a transcript and summary (`video.hasKnowledge`): with a course and in `READY`, the knowledge panel goes under the player. */
  hasKnowledge?: boolean;
  /** Whoever edits the course: the panel offers «Descargar Markdown». */
  canEdit?: boolean;
  /** The course item: with `canEdit` and without knowledge, «Transcribir» / «Transcribiendo…» go under the player. */
  item?: MaterialItemDto;
}

const RESUME_END_MARGIN = 5;

/** `&start=<s>` of the video-service embed, only if there is a position to resume. */
function withStart(embedUrl: string, start: number | undefined): string {
  return start && start > 0 ? `${embedUrl}${embedUrl.includes('?') ? '&' : '?'}start=${Math.floor(start)}` : embedUrl;
}

const sameOrigin = (url: string, origin: string | null | undefined) => {
  try { return !!origin && new URL(url).origin === origin; } catch { return false; }
};

export function VideoPlayer({ itemId, title, status, provider, controlRef, initialTime, durationSeconds, courseId, hasKnowledge = false, canEdit = false, item }: VideoPlayerProps) {
  const t = useTranslations('material');
  const tds = useTranslations('common.dataSaver');
  // With data saver the iframe waits for a click. It is decided once on mount: flipping the switch does not unmount a running player.
  const { active } = useDataSaver();
  const [saver] = useState(() => active);
  const gate = (frame: ReactNode) => (saver
    ? <ClickToLoad label={tds('loadVideo')} title={t('videoTitle', { title })} className="aspect-video w-full">{frame}</ClickToLoad>
    : frame);
  // The <video> control arrives by ref; the panel (and whoever passes `controlRef`) get a stable object that delegates to it, regardless of when each one mounts.
  // With the video service, the control is the iframe one (`service`), set once the delivery origin is known.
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
  // Student progress: only measured if the server says so (`tracked`); whoever edits generates no extra request.
  const progress = useCourseProgress(courseId, !!courseId);
  const tracked = progress.data?.tracked === true;
  const beacon = useProgressBeacon(courseId, itemId, tracked);
  const mine = progress.data?.items?.find((i) => i.itemId === itemId);
  // Resume only if there is something to resume: not at the end (position less than 5 s from the known duration) nor on a completed video.
  const resumeAt = mine?.position;
  const nearEnd = mine?.completed === true || (!!durationSeconds && resumeAt !== undefined && resumeAt >= durationSeconds - RESUME_END_MARGIN);
  const start = initialTime ?? (resumeAt && resumeAt > 5 && !nearEnd ? resumeAt : undefined);
  // The initial position is applied once (on the first `loadedmetadata`): with a course it waits for the progress; an error does not block playback.
  const waitingProgress = !!courseId && progress.isPending;
  const embedUrl = data && data.type !== 'file' ? data.embedUrl : undefined;
  const vs = data?.type === 'iframe' && data.protocol === 'video-service' ? data : undefined;
  const playerOrigin = vs?.playerOrigin ?? null;
  // Video service: the `timeupdate`s always feed the control (comments), and the heartbeat only if progress is measured.
  // The video «has started» with the first tick: only then can the mini player dock while reading below it.
  const [startedItem, setStartedItem] = useState<string>();
  const started = startedItem === itemId;
  const vsBeacon = useMemo(() => ({
    onTick: (time: number, duration?: number) => { setStartedItem(itemId); service.current?.onTimeupdate(time); if (tracked) beacon.onTick(time, duration); },
    onStop: (time?: number) => { if (tracked) beacon.onStop(time); },
  }), [beacon, tracked, itemId]);
  // Token expired mid-class: another playback is requested and its `base` goes to the iframe with `setSource`, without reloading it or losing the second.
  const onTokenExpired = useCallback((currentTime: number) => {
    void reload().then((next) => { if (next?.base) service.current?.setSource(next.base, currentTime); });
  }, [reload]);
  const frame = useIframeProgress(vs ? 'video-service' : 'youtube', embedUrl ?? undefined, vs ? vsBeacon : beacon, vs ? true : tracked && data?.protocol === 'youtube', { playerOrigin, onTokenExpired });
  const iframeControl = useMemo(() => (playerOrigin ? createIframeVideoControl(frame.iframeRef, playerOrigin) : null), [frame.iframeRef, playerOrigin]);
  useEffect(() => { service.current = iframeControl; }, [iframeControl]);
  // The iframe `src` is set once (with the resume position already known): a renewal brings another `embedUrl` and must not reload it.
  const [frameSrc, setFrameSrc] = useState<string>();
  if (!frameSrc && vs?.embedUrl && !waitingProgress && isHttpsUrl(vs.embedUrl) && sameOrigin(vs.embedUrl, playerOrigin)) setFrameSrc(withStart(vs.embedUrl, start));
  // Knowledge (transcript, chapters…): only if it exists; the panel renders nothing if the server answers 404.
  const knowledge = courseId && hasKnowledge && status === 'READY' ? <LazyVideoKnowledgePanel itemId={itemId} title={title} control={control} canEdit={canEdit} courseId={courseId} /> : null;
  const transcribe = courseId && canEdit && item?.video?.provider === 'VIDEO_SERVICE' && item.video.status === 'READY' && !hasKnowledge ? <div><TranscribeButton courseId={courseId} item={item} /></div> : null;
  if (status === 'FAILED') return <Alert tone="danger">{t('videoFailedBody')}</Alert>;
  if (!ready) return <Alert tone="info">{t('videoProcessing')}</Alert>;
  if (isError) {
    // 409 (VIDEO_NOT_READY, MEDIA_NOT_CONFIGURED…) has its own message; 404 and the rest, the player's generic one.
    const known = isApiError(error) && error.status === 409;
    return <Alert tone="danger">{known ? materialErrorMessage(error, t, t('videoPlaybackError')) : t('videoPlaybackError')}</Alert>;
  }
  if (!data) return <Skeleton variant="rect" className="aspect-video w-full rounded-xl" />;
  if (data.type === 'file') {
    // S3 (ADR-0028): native video with a 1 h URL; if it expires midway, another one is requested and it resumes at the same second.
    if (!data.url || !isHttpUrl(data.url)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
    if (waitingProgress) return <Skeleton variant="rect" className="aspect-video w-full rounded-xl" />;
    return (
      <div className="grid gap-8">
        <DockedPlayer started={started} control={control}>
        <NativeVideo key={itemId} src={data.url} title={t('videoTitle', { title })} unsupportedLabel={t('videoCannotPlay')} failedLabel={t('videoPlaybackError')} onExpired={() => { void reload(); }} controlRef={inner} initialTime={start} preload={saver ? 'none' : 'metadata'}
          onPlayback={(e) => {
            // The report does not depend on `tracked`: the teacher's preview also plays from the edge and counts.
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
        {/* Comments only in READY: while processing the duration is not reliable yet to anchor them. */}
        {courseId && status === 'READY' ? <LazyVideoCommentsPanel courseId={courseId} itemId={itemId} control={control} /> : null}
      </div>
    );
  }
  if (!data.embedUrl || !isHttpsUrl(data.embedUrl)) return <Alert tone="danger">{t('videoPlaybackError')}</Alert>;
  return gate(<VideoFrame src={data.embedUrl} title={t('videoTitle', { title })} iframeRef={frame.iframeRef} onLoad={frame.onLoad} />);
}
