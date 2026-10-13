'use client';
import { ChevronLeft, ChevronRight, Download, ExternalLink } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, buttonVariants, Card, CardContent, Link, Skeleton, useToast, VideoFrame } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { MaterialFileInfo, MaterialItemDto } from '@/lib/api/types';
import { canShowInline } from '@/lib/material/files';
import { fetchFileUrl } from '@/lib/material/hooks';
import type { FlatItem } from '@/lib/material/outline';
import { useCompleteOnOpen, useCourseProgress, useProgressBeacon } from '@/lib/progress/hooks';
import { youtubeEmbedUrl } from '@/lib/progress/iframe-protocols';
import { IFRAME_ADAPTERS_ENABLED, useIframeProgress } from '@/lib/progress/use-iframe-progress';
import { VideoPlayer } from './video-player';
import { forumHref, itemMeta } from './item-meta';

const YOUTUBE_EMBED_ORIGIN = 'https://www.youtube-nocookie.com';
function isYouTubeEmbed(url: string | null | undefined): boolean {
  if (!url) return false;
  try { return new URL(url).origin === YOUTUBE_EMBED_ORIGIN; } catch { return false; }
}

/** La URL firmada vive 10 min en el servidor: se considera fresca 4 min y se descarta a los 9, antes de que caduque. */
const SIGNED_URL_STALE_MS = 4 * 60_000;
const SIGNED_URL_GC_MS = 9 * 60_000;
/** Tras un error de carga se pide una URL nueva como mucho una vez por este intervalo: evita bucles si el fallo no es la caducidad. */
const REFETCH_GUARD_MS = 30_000;

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export interface ItemViewerProps { courseId: string; entry: FlatItem; position: number; total: number; onPrevious?: () => void; onNext?: () => void; onBack: () => void;
  /** Segundo inicial del vídeo (enlace `?t=`), ya validado; solo aplica al <video> nativo. */
  initialTime?: number }

export function ItemViewer({ courseId, entry, position, total, onPrevious, onNext, onBack, initialTime }: ItemViewerProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const { item, section } = entry;
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, [item.id]);
  const titleId = `viewer-title-${item.id}`;
  return (
    <article key={item.id} aria-labelledby={titleId} className="grid animate-in gap-6 fade-in-0 slide-in-from-bottom-1 duration-200 ease-out motion-reduce:animate-none">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <Button variant="ghost" size="sm" onClick={onBack} leading={<ChevronLeft {...ICON} />}>{t('backToList')}</Button>
        <span className="text-sm tabular-nums text-fg-muted">{t('viewerPosition', { position, total })}</span>
      </div>
      <header className="grid gap-2">
        <p className="ds-overline">{section.title}</p>
        <h3 id={titleId} ref={heading} tabIndex={-1} className="text-xl font-semibold tracking-tight text-fg-primary focus:outline-none">{item.title}</h3>
      </header>
      <ItemBody courseId={courseId} item={item} initialTime={initialTime} />
      <nav aria-label={t('viewerNav')} className="flex items-center justify-between gap-4 border-t border-border-subtle pt-6">
        <Button variant="secondary" onClick={onPrevious} disabled={!onPrevious} leading={<ChevronLeft {...ICON} />}>{tc('previous')}</Button>
        <Button variant="secondary" onClick={onNext} disabled={!onNext} trailing={<ChevronRight {...ICON} />}>{tc('next')}</Button>
      </nav>
    </article>
  );
}

function ItemBody({ courseId, item, initialTime }: { courseId: string; item: MaterialItemDto; initialTime?: number }) {
  const t = useTranslations('material');
  // Progreso (hooks antes de cualquier return): con `tracked=false` (quien edita) no hacen nada y no hay más peticiones que el GET del progreso.
  const tracked = useCourseProgress(courseId).data?.tracked === true;
  const youtube = !!item.video && item.video.provider === 'YOUTUBE' && isYouTubeEmbed(item.video.embedUrl);
  const beacon = useProgressBeacon(courseId, item.id, tracked && youtube);
  const yt = useIframeProgress('youtube', item.video?.embedUrl ?? undefined, beacon, tracked && youtube);
  useCompleteOnOpen(courseId, item.id, tracked && (item.kind === 'FILE' || item.kind === 'LINK'));
  if (item.kind === 'FORUM') return <div><Link href={forumHref(courseId, item.id)} variant="button" buttonVariant="primary">{t('goToForum')}</Link></div>;
  if (item.video && item.video.provider !== 'YOUTUBE') return <VideoPlayer courseId={courseId} itemId={item.id} title={item.title} status={item.video.status} initialTime={initialTime} durationSeconds={item.video.durationSeconds} />;
  if (item.video) {
    // Solo se incrusta el origen de YouTube sin cookies; cualquier otra URL del DTO no se renderiza.
    if (!isYouTubeEmbed(item.video.embedUrl)) return <p className="text-sm text-fg-muted">{t('noPreview')}</p>;
    // `enablejsapi=1` solo cuando se mide: sin progreso el embed queda exactamente como antes.
    const active = tracked && IFRAME_ADAPTERS_ENABLED;
    return <VideoFrame src={active ? youtubeEmbedUrl(item.video.embedUrl!) : item.video.embedUrl!} title={t('videoTitle', { title: item.title })} iframeRef={yt.iframeRef} onLoad={yt.onLoad} />;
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
  const { toast } = useToast();
  const inline = canShowInline(file.contentType);
  const { data, isError, refetch } = useApiQuery<{ url: string }>(['material-file', item.id, 'inline'], `tenant/items/${encodeURIComponent(item.id)}/file?disposition=inline`,
    { enabled: inline, staleTime: SIGNED_URL_STALE_MS, gcTime: SIGNED_URL_GC_MS });
  const [downloading, setDownloading] = useState(false);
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

  let preview = null;
  if (inline && data?.url) {
    if (file.contentType === 'application/pdf') preview = <iframe src={data.url} title={t('pdfTitle', { title: item.title })} ref={frameRef} className="h-[70dvh] w-full rounded-xl border border-border-subtle bg-bg-surface" />;
    else if (file.contentType.startsWith('image/')) preview = <img src={data.url} alt={item.title} className="max-h-[70dvh] w-auto max-w-full rounded-xl object-contain" />;
    else if (file.contentType.startsWith('audio/')) preview = <audio ref={audioRef} controls src={data.url} onError={onAudioError} onLoadedMetadata={onAudioLoaded} className="w-full" aria-label={item.title} />;
    else preview = <iframe src={data.url} title={t('pdfTitle', { title: item.title })} sandbox="" className="h-[50dvh] w-full rounded-xl border border-border-subtle bg-bg-surface" />;
  }
  return (
    <div className="grid gap-5">
      {inline && isError ? <Alert tone="danger">{t('previewError')}</Alert> : null}
      {preview ?? (inline && !isError ? <Skeleton className="h-[50dvh]" /> : <p className="text-sm text-fg-muted">{t('noPreview')}</p>)}
      <div className="flex flex-wrap items-center gap-4">
        <Button onClick={download} loading={downloading} leading={<Download {...ICON} />}>{t('download')}</Button>
        <span className="text-sm text-fg-muted">{itemMeta(item)}</span>
      </div>
    </div>
  );
}
