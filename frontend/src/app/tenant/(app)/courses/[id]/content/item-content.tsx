'use client';
import dynamic from 'next/dynamic';
import { Download, ExternalLink } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useDataSaver } from '@/components/app/data-saver';
import { Alert, Button, buttonVariants, Card, CardContent, ClickToLoad, Link, Skeleton, useToast, VideoFrame } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { MaterialFileInfo, MaterialItemDto } from '@/lib/api/types';
import { canShowInline } from '@/lib/material/files';
import { fetchFileUrl } from '@/lib/material/hooks';
import { formatBytes } from '@/lib/utils/datetime';
import { useCompleteOnOpen, useCourseProgress, useProgressBeacon } from '@/lib/progress/hooks';
import { youtubeEmbedUrl } from '@/lib/progress/iframe-protocols';
import { IFRAME_ADAPTERS_ENABLED, useIframeProgress } from '@/lib/progress/use-iframe-progress';
import { VideoPlayer } from './video-player';
import { forumHref, itemMeta } from './item-meta';

/** El panel de la tarea (formulario, subidas, estados) va en su propio chunk y se declara aquí, no en `lazy.tsx`: solo el aula lo conoce y la ficha del curso no lo cuenta en su presupuesto. */
const LazyAssignmentPanel = dynamic(() => import('./assignment-panel').then((m) => m.AssignmentPanel),
  { loading: () => <div className="grid gap-5" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-16" /></div> });
/** El cuestionario (vista del estudiante o panel del personal), igual que la tarea: su propio chunk, solo en el aula. */
const LazyQuizPanel = dynamic(() => import('./quiz-panel').then((m) => m.QuizPanel),
  { loading: () => <div className="grid gap-5" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-16" /></div> });
/** La actividad SCORM (vista del estudiante o panel del personal): su propio chunk, solo en el aula. */
const LazyScormPanel = dynamic(() => import('./scorm-panel').then((m) => m.ScormPanel),
  { loading: () => <div className="grid gap-5" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-16" /></div> });

export const YOUTUBE_EMBED_ORIGIN = 'https://www.youtube-nocookie.com';
export function isYouTubeEmbed(url: string | null | undefined): boolean {
  if (!url) return false;
  try { return new URL(url).origin === YOUTUBE_EMBED_ORIGIN; } catch { return false; }
}

/** La URL firmada vive 10 min en el servidor: se considera fresca 4 min y se descarta a los 9, antes de que caduque. */
export const SIGNED_URL_STALE_MS = 4 * 60_000;
export const SIGNED_URL_GC_MS = 9 * 60_000;
/** Tras un error de carga se pide una URL nueva como mucho una vez por este intervalo: evita bucles si el fallo no es la caducidad. */
export const REFETCH_GUARD_MS = 30_000;

export const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export function ItemContent({ courseId, item, initialTime, canEdit = false }: { courseId: string; item: MaterialItemDto; initialTime?: number; canEdit?: boolean }) {
  const t = useTranslations('material');
  const tds = useTranslations('common.dataSaver');
  // Con el ahorro de datos el embed de YouTube espera al clic; se decide al montar para no desmontar un vídeo en marcha.
  const { active: saverActive } = useDataSaver();
  const [saver] = useState(() => saverActive);
  // Progreso (hooks antes de cualquier return): con `tracked=false` (quien edita) no hacen nada y no hay más peticiones que el GET del progreso.
  const tracked = useCourseProgress(courseId).data?.tracked === true;
  const youtube = !!item.video && item.video.provider === 'YOUTUBE' && isYouTubeEmbed(item.video.embedUrl);
  const beacon = useProgressBeacon(courseId, item.id, tracked && youtube);
  const yt = useIframeProgress('youtube', item.video?.embedUrl ?? undefined, beacon, tracked && youtube);
  useCompleteOnOpen(courseId, item.id, tracked && (item.kind === 'FILE' || item.kind === 'LINK'));
  if (item.kind === 'ASSIGNMENT') return <LazyAssignmentPanel courseId={courseId} item={item} />;
  if (item.kind === 'QUIZ') return <LazyQuizPanel courseId={courseId} item={item} canEdit={canEdit} />;
  if (item.kind === 'SCORM') return <LazyScormPanel courseId={courseId} item={item} canEdit={canEdit} />;
  if (item.kind === 'FORUM') return <div><Link href={forumHref(courseId, item.id)} variant="button" buttonVariant="primary">{t('goToForum')}</Link></div>;
  if (item.video && item.video.provider !== 'YOUTUBE') return <VideoPlayer courseId={courseId} itemId={item.id} title={item.title} status={item.video.status} provider={item.video.provider} initialTime={initialTime} durationSeconds={item.video.durationSeconds}
    hasKnowledge={item.video.hasKnowledge === true} canEdit={canEdit} item={item} />;
  if (item.video) {
    // Solo se incrusta el origen de YouTube sin cookies; cualquier otra URL del DTO no se renderiza.
    if (!isYouTubeEmbed(item.video.embedUrl)) return <p className="text-sm text-fg-muted">{t('noPreview')}</p>;
    // `enablejsapi=1` solo cuando se mide: sin progreso el embed queda exactamente como antes.
    const active = tracked && IFRAME_ADAPTERS_ENABLED;
    const frame = <VideoFrame src={active ? youtubeEmbedUrl(item.video.embedUrl!) : item.video.embedUrl!} title={t('videoTitle', { title: item.title })} iframeRef={yt.iframeRef} onLoad={yt.onLoad} />;
    return saver ? <ClickToLoad label={tds('loadVideo')} title={t('videoTitle', { title: item.title })} className="aspect-video w-full">{frame}</ClickToLoad> : frame;
  }
  if (item.link) {
    // Solo http(s): un javascript: o data: en el DTO no debe llegar a un href.
    if (!/^https?:\/\//i.test(item.link.url)) return <p className="text-sm text-fg-muted">{t('noPreview')}</p>;
    return (
      <Card>
        <CardContent className="grid gap-5">
          <p className="break-all text-sm text-fg-muted">{item.link.url}</p>
          <div>
            {/* Enlace con aspecto de botón (buttonVariants): `Button asChild` no admite icono y texto como hijos múltiples. */}
            <a href={item.link.url} target="_blank" rel="noopener noreferrer" className={buttonVariants({ variant: 'primary', size: 'md' })}>
              {t('openLink')}<ExternalLink {...ICON} className="size-icon" /><span className="sr-only"> ({t('openLinkHint')})</span>
            </a>
          </div>
        </CardContent>
      </Card>
    );
  }
  if (item.file) return <FileBody item={item} file={item.file} />;
  return <p className="text-sm text-fg-muted">{t('noPreview')}</p>;
}

function FileBody({ item, file }: { item: MaterialItemDto; file: MaterialFileInfo }) {
  const t = useTranslations('material');
  const te = useTranslations('errors');
  const tds = useTranslations('common.dataSaver');
  const { toast } = useToast();
  const inline = canShowInline(file.contentType);
  // Con el ahorro de datos la vista previa (y su URL firmada) espera al clic; se decide al montar para no desmontar lo ya mostrado. El audio no cambia: usa su `preload` nativo.
  const { active } = useDataSaver();
  const [saver] = useState(() => active);
  const [downloading, setDownloading] = useState(false);

  /** La URL firmada lleva Content-Disposition: attachment; un <a> efímero la abre sin salir de la página. */
  const download = async () => {
    setDownloading(true);
    try {
      const url = await fetchFileUrl(item.id, 'attachment');
      const a = document.createElement('a');
      a.href = url;
      a.rel = 'noopener';
      document.body.appendChild(a);
      a.click();
      a.remove();
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    } finally {
      setDownloading(false);
    }
  };

  const preview = <FilePreview item={item} file={file} inline={inline} />;
  const gated = saver && inline && !file.contentType.startsWith('audio/');
  return (
    <div className="grid gap-5">
      {gated
        // La URL firmada se pide al montar `FilePreview`, o sea al pulsar «Ver»: un recuadro abierto mucho rato no guarda una URL caducada.
        ? <ClickToLoad label={tds('view')} title={file.filename} meta={formatBytes(file.sizeBytes)} className={file.contentType === 'application/pdf' ? 'min-h-[40dvh] w-full' : 'w-full'}>{preview}</ClickToLoad>
        : preview}
      <div className="flex flex-wrap items-center gap-4">
        <Button onClick={download} loading={downloading} leading={<Download {...ICON} />}>{t('download')}</Button>
        <span className="text-sm text-fg-muted">{itemMeta(item)}</span>
      </div>
    </div>
  );
}

/** Vista previa del archivo (PDF, imagen, audio o genérica) con su URL firmada; la pide al montarse. */
function FilePreview({ item, file, inline }: { item: MaterialItemDto; file: MaterialFileInfo; inline: boolean }) {
  const t = useTranslations('material');
  const { data, isError, refetch } = useApiQuery<{ url: string }>(['material-file', item.id, 'inline'], `tenant/items/${encodeURIComponent(item.id)}/file?disposition=inline`,
    { enabled: inline, staleTime: SIGNED_URL_STALE_MS, gcTime: SIGNED_URL_GC_MS });
  const audioRef = useRef<HTMLAudioElement>(null);
  const frameRef = useRef<HTMLIFrameElement>(null);
  const lastRefetch = useRef(0);
  const resume = useRef<{ time: number; play: boolean } | null>(null);

  /** La URL pudo caducar a mitad de reproducción/lectura (403 en los rangos): se pide otra, como mucho una vez cada 30 s. */
  const refreshUrl = useCallback(() => {
    const now = Date.now();
    if (now - lastRefetch.current < REFETCH_GUARD_MS) return false;
    lastRefetch.current = now;
    void refetch();
    return true;
  }, [refetch]);
  // React no enlaza `error` en los <iframe> (no hay onError): se escucha el evento nativo.
  const frameUrl = data?.url;
  useEffect(() => {
    const el = frameRef.current;
    if (!el) return;
    el.addEventListener('error', refreshUrl);
    return () => el.removeEventListener('error', refreshUrl);
  }, [frameUrl, refreshUrl]);
  const onAudioError = () => {
    const el = audioRef.current;
    const snapshot = el ? { time: el.currentTime, play: !el.paused } : null;
    if (refreshUrl()) resume.current = snapshot;
  };
  const onAudioLoaded = () => {
    const el = audioRef.current;
    const r = resume.current;
    if (!el || !r) return;
    resume.current = null;
    el.currentTime = r.time;
    if (r.play) void el.play()?.catch(() => {});
  };

  let preview = null;
  if (inline && data?.url) {
    if (file.contentType === 'application/pdf') preview = <iframe src={data.url} title={t('pdfTitle', { title: item.title })} ref={frameRef} className="h-[70dvh] w-full rounded-xl border border-border-subtle bg-bg-surface" />;
    else if (file.contentType.startsWith('image/')) preview = <img src={data.url} alt={item.title} className="max-h-[70dvh] w-auto max-w-full rounded-xl object-contain" />;
    else if (file.contentType.startsWith('audio/')) preview = <audio ref={audioRef} controls src={data.url} onError={onAudioError} onLoadedMetadata={onAudioLoaded} className="w-full" aria-label={item.title} />;
    else preview = <iframe src={data.url} title={t('pdfTitle', { title: item.title })} sandbox="" className="h-[50dvh] w-full rounded-xl border border-border-subtle bg-bg-surface" />;
  }
  return (
    <>
      {inline && isError ? <Alert tone="danger">{t('previewError')}</Alert> : null}
      {preview ?? (inline && !isError ? <Skeleton className="h-[50dvh]" /> : <p className="text-sm text-fg-muted">{t('noPreview')}</p>)}
    </>
  );
}
