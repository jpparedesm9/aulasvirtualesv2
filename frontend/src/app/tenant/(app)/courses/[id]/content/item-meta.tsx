'use client';
import { BookOpen, CirclePlay, ClipboardCheck, FileText, Link2, ListChecks, MessagesSquare, Package, RefreshCw } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { lazy, Suspense, useEffect, useState } from 'react';
import { Badge, Button, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import type { MaterialItemDto } from '@/lib/api/types';
import { materialErrorMessage } from '@/lib/material/errors';
import { INGEST_WAIT_MS } from '@/lib/material/hooks';
import { extensionOf, hostOf } from '@/lib/material/files';
import { useRequestVideoTranscription } from '@/lib/material/knowledge';
import { subtitleLanguageNames } from '@/lib/material/subtitles';
import { formatBytes } from '@/lib/utils/datetime';

export const KIND_ICONS = { PAGE: BookOpen, FILE: FileText, LINK: Link2, VIDEO: CirclePlay, FORUM: MessagesSquare, ASSIGNMENT: ClipboardCheck, QUIZ: ListChecks, SCORM: Package } as const;

/** Página de la actividad de un ítem FORUM (la resuelve el servidor a su espacio). */
export const forumHref = (courseId: string, itemId: string) => `/courses/${encodeURIComponent(courseId)}/community/activities/${encodeURIComponent(itemId)}`;

/** Panel de entregas y calificación de una tarea (solo quien edita el curso). */
export const assignmentHref = (courseId: string, itemId: string) => `/courses/${encodeURIComponent(courseId)}/assignments/${encodeURIComponent(itemId)}`;

/** 75 → "1:15"; 3725 → "1:02:05". */
export function formatDuration(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const pad = (n: number) => String(n).padStart(2, '0');
  return h > 0 ? `${h}:${pad(m)}:${pad(s % 60)}` : `${m}:${pad(s % 60)}`;
}

/** Línea secundaria: tamaño y extensión del archivo, host del enlace, «YouTube» o la duración del vídeo de Bunny. */
export function itemMeta(item: MaterialItemDto): string {
  if (item.file) return [formatBytes(item.file.sizeBytes), extensionOf(item.file.filename).toUpperCase()].filter(Boolean).join(' · ');
  if (item.link) return hostOf(item.link.url);
  if (item.video) return item.video.provider === 'YOUTUBE' ? 'YouTube' : item.video.durationSeconds ? formatDuration(item.video.durationSeconds) : '';
  return '';
}

/** Insignia «Transcrito»: el vídeo tiene transcripción y resumen (`video.hasKnowledge`, spec VIDEO_SERVICE §3.9). */
export function TranscribedBadge({ item }: { item: MaterialItemDto }) {
  const t = useTranslations('videoKnowledge');
  return item.video?.hasKnowledge ? <Badge tone="info" size="sm">{t('transcribed')}</Badge> : null;
}

/** «Subtítulos: Español, English» para quien edita un vídeo del servicio de vídeo; sin idiomas no pinta nada. Quien llama decide si el usuario edita. */
export function VideoSubtitles({ item }: { item: MaterialItemDto }) {
  const t = useTranslations('videoKnowledge');
  const locale = useLocale();
  const video = item.video;
  if (!video || video.provider !== 'VIDEO_SERVICE') return null;
  const names = subtitleLanguageNames(video.subtitleLanguages, locale);
  if (names.length === 0) return null;
  return <span className="truncate">{t('subtitles', { languages: names.join(', ') })}</span>;
}

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

const LazyRetranscribeDialog = lazy(() => import('./retranscribe-dialog').then((m) => ({ default: m.RetranscribeDialog })));

/**
 * «Volver a transcribir»: botón que, tras confirmar en un diálogo (`reanalyze: true`, tiene costo), pide un análisis nuevo. Vive junto al
 * botón de descarga del Markdown en el panel de conocimiento y, si el servicio dice que ya hay transcripción, en lugar de «Transcribir».
 * El diálogo se carga al pulsarlo (`React.lazy`: no se monta al cargar la página).
 */
export function RetranscribeButton({ courseId, itemId, size = 'sm' }: { courseId: string; itemId: string; size?: 'sm' | 'md' }) {
  const t = useTranslations('videoKnowledge');
  const [open, setOpen] = useState(false);
  return (
    <>
      <Button size={size} variant="secondary" leading={<RefreshCw {...ICON} />} onClick={() => setOpen(true)}>{t('retranscribe')}</Button>
      {open ? <Suspense fallback={null}><LazyRetranscribeDialog courseId={courseId} itemId={itemId} open={open} onOpenChange={setOpen} /></Suspense> : null}
    </>
  );
}

/**
 * «Transcribir» para quien edita un vídeo `READY` del servicio de vídeo: sin análisis (`none`) o con el último fallido, el botón; en curso
 * (`queued`/`running`, o `ready` con la ingesta aún pendiente menos de `INGEST_WAIT_MS`), la insignia «Transcribiendo…»; pasado ese tope «Volver a transcribir»; con conocimiento no pinta nada (ahí está
 * `TranscribedBadge` y «Volver a transcribir» en el panel). Quien llama decide si el usuario edita. Los errores del servicio salen como
 * aviso con el texto del problema y no se reintenta nada; si ya había transcripción (`VIDEO_ANALYSIS_EXISTS`) se ofrece «Volver a transcribir».
 */
export function TranscribeButton({ courseId, item }: { courseId: string; item: MaterialItemDto }) {
  const t = useTranslations('videoKnowledge');
  const tm = useTranslations('material');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const request = useRequestVideoTranscription(courseId, item.id);
  const [exists, setExists] = useState(false);
  const [gaveUp, setGaveUp] = useState(false);
  const video = item.video;
  const ingesting = video?.analysisStatus === 'ready' && video.hasKnowledge !== true;
  // El análisis está listo pero el conocimiento no llega (la ingesta se atascó): pasado el tope de espera, «Transcribiendo…» deja de afirmarse
  useEffect(() => {
    if (!ingesting) return;
    const id = setTimeout(() => setGaveUp(true), INGEST_WAIT_MS);
    return () => { clearTimeout(id); setGaveUp(false); };
  }, [ingesting]);
  if (!video || video.provider !== 'VIDEO_SERVICE' || video.status !== 'READY' || video.hasKnowledge === true) return null;
  const status = video.analysisStatus;
  if (gaveUp) return <RetranscribeButton courseId={courseId} itemId={item.id} />;
  if (status === 'queued' || status === 'running' || status === 'ready') return <Badge tone="info" size="sm">{t('transcribing')}</Badge>;
  if (exists) return <RetranscribeButton courseId={courseId} itemId={item.id} />;
  const failed = status === 'failed';
  const run = () => request.mutate(undefined, {
    onSuccess: () => toast({ title: t('transcribeRequested'), tone: 'success' }),
    onError: (e) => {
      if (isApiError(e) && e.code === 'VIDEO_ANALYSIS_EXISTS') setExists(true);
      toast({ title: materialErrorMessage(e, tm, te('generic')), tone: 'danger' });
    },
  });
  return (
    <>
      <Button size="sm" variant="secondary" loading={request.isPending} onClick={run} leading={<RefreshCw {...ICON} />} aria-describedby={failed ? `transcribe-failed-${item.id}` : undefined}>{t('transcribe')}</Button>
      {failed ? <span id={`transcribe-failed-${item.id}`} className="sr-only">{t('transcribeFailedHint')}</span> : null}
    </>
  );
}
