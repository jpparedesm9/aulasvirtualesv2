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

/** Activity page of a FORUM item (the server resolves it to its space). */
export const forumHref = (courseId: string, itemId: string) => `/courses/${encodeURIComponent(courseId)}/community/activities/${encodeURIComponent(itemId)}`;

/** Submissions and grading panel of an assignment (only for whoever edits the course). */
export const assignmentHref = (courseId: string, itemId: string) => `/courses/${encodeURIComponent(courseId)}/assignments/${encodeURIComponent(itemId)}`;

/** 75 → "1:15"; 3725 → "1:02:05". */
export function formatDuration(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const pad = (n: number) => String(n).padStart(2, '0');
  return h > 0 ? `${h}:${pad(m)}:${pad(s % 60)}` : `${m}:${pad(s % 60)}`;
}

/** Secondary line: file size and extension, link host, «YouTube» or the duration of a hosted video. */
export function itemMeta(item: MaterialItemDto): string {
  if (item.file) return [formatBytes(item.file.sizeBytes), extensionOf(item.file.filename).toUpperCase()].filter(Boolean).join(' · ');
  if (item.link) return hostOf(item.link.url);
  if (item.video) return item.video.provider === 'YOUTUBE' ? 'YouTube' : item.video.durationSeconds ? formatDuration(item.video.durationSeconds) : '';
  return '';
}

/** «Transcrito» badge: the video has a transcript and summary (`video.hasKnowledge`, spec VIDEO_SERVICE §3.9). */
export function TranscribedBadge({ item }: { item: MaterialItemDto }) {
  const t = useTranslations('videoKnowledge');
  return item.video?.hasKnowledge ? <Badge tone="info" size="sm">{t('transcribed')}</Badge> : null;
}

/** «Subtítulos: Español, English» for whoever edits a video-service video; renders nothing without languages. The caller decides whether the user edits. */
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
 * «Volver a transcribir»: a button that, after confirming in a dialog (`reanalyze: true`, it has a cost), asks for a new analysis. It
 * lives next to the Markdown download button in the knowledge panel and, if the service says there is already a transcript, in place of
 * «Transcribir». The dialog is loaded on click (`React.lazy`: not mounted when the page loads).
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
 * «Transcribir» for whoever edits a `READY` video-service video: without analysis (`none`) or with the last one failed, the button; in
 * progress (`queued`/`running`, or `ready` with the ingestion still pending for less than `INGEST_WAIT_MS`), the «Transcribiendo…» badge;
 * past that limit, «Volver a transcribir»; with knowledge it renders nothing (there are `TranscribedBadge` and «Volver a transcribir» in
 * the panel). The caller decides whether the user edits. Service errors show as a notice with the problem text and nothing is retried; if
 * there already was a transcript (`VIDEO_ANALYSIS_EXISTS`) «Volver a transcribir» is offered.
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
  // The analysis is ready but the knowledge does not arrive (ingestion got stuck): past the wait limit, «Transcribiendo…» is no longer claimed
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
