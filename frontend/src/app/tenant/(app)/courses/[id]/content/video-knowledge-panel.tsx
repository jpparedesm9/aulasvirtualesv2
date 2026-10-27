'use client';
import { Download, Search } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useMemo, useState, type ReactNode } from 'react';
import { Button, Input, Tabs, TabsContent, TabsList, TabsTrigger, useToast } from '@/components/ui';
import type { NativeVideoControl } from '@/components/ui/native-video';
import type { VideoKnowledgeDto } from '@/lib/api/types';
import { downloadKnowledgeMarkdown, useVideoKnowledge } from '@/lib/material/knowledge';
import { fold } from '@/lib/material/outline';
import { formatSecond } from '@/lib/video-comments/time';
import { cn } from '@/lib/utils/cn';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
/** Cada cuánto se mira la posición del reproductor para resaltar el capítulo actual. */
const CURRENT_POLL_MS = 1_000;

export interface VideoKnowledgePanelProps {
  itemId: string; title: string;
  /** Control del reproductor (S3 nativo o iframe del servicio de vídeo): los clics en capítulos, preguntas o la transcripción saltan ahí y reproducen. */
  control: NativeVideoControl;
  /** Quien edita el curso puede descargar el Markdown (el backend responde 403 al resto). */
  canEdit?: boolean;
}

/**
 * Transcripción, resumen y capítulos del vídeo (spec VIDEO_SERVICE §3.9). Todo el texto lo escribe un modelo: se pinta siempre como
 * nodos de texto de React, nunca como HTML. Sin conocimiento (404) o mientras carga no se pinta nada: ni esqueleto ni error.
 */
export function VideoKnowledgePanel({ itemId, title, control, canEdit = false }: VideoKnowledgePanelProps) {
  const { data } = useVideoKnowledge(itemId);
  if (!data) return null;
  return <PanelBody itemId={itemId} title={title} control={control} canEdit={canEdit} doc={data} />;
}

/** Botón de salto: el minuto a la izquierda y el texto que se le pase; clic → `seek(sec, true)`. */
function SeekButton({ sec, control, children, current = false, className }: { sec: number; control: NativeVideoControl; children: ReactNode; current?: boolean; className?: string }) {
  return (
    <button type="button" onClick={() => control.seek(sec, true)} aria-current={current ? 'true' : undefined}
      className={cn('grid w-full grid-cols-[4.5rem_minmax(0,1fr)] items-baseline gap-3 rounded-md px-3 py-2 text-left text-sm transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring',
        current && 'bg-accent-soft', className)}>
      <span className="tabular-nums text-fg-link">{formatSecond(sec)}</span>
      <span className="min-w-0 break-words text-fg-default">{children}</span>
    </button>
  );
}

function PanelBody({ itemId, title, control, canEdit, doc }: Required<VideoKnowledgePanelProps> & { doc: VideoKnowledgeDto }) {
  const t = useTranslations('videoKnowledge');
  const { toast } = useToast();
  const headingId = useId();
  const [expanded, setExpanded] = useState(false);
  const [filter, setFilter] = useState('');
  const [downloading, setDownloading] = useState(false);
  const [now, setNow] = useState(() => control.currentTime());
  // El capítulo actual se resalta con la posición del reproductor (no hay evento común a <video> e iframe: se consulta cada segundo).
  useEffect(() => {
    if (doc.chapters.length === 0) return;
    const id = setInterval(() => setNow(control.currentTime()), CURRENT_POLL_MS);
    return () => clearInterval(id);
  }, [control, doc.chapters.length]);
  const currentChapter = doc.chapters.findIndex((c) => now >= c.startSec && now < c.endSec);
  const segments = useMemo(() => doc.transcript?.segments ?? [], [doc]);
  const needle = fold(filter.trim());
  const shown = useMemo(() => (needle ? segments.filter((s) => fold(s.text).includes(needle)) : segments), [segments, needle]);
  const { summary } = doc;
  const detailedId = `${headingId}-detailed`;

  const download = async () => {
    setDownloading(true);
    try { await downloadKnowledgeMarkdown(itemId, `${title}.md`); }
    catch { toast({ title: t('downloadError'), tone: 'danger' }); }
    finally { setDownloading(false); }
  };

  return (
    <section aria-labelledby={headingId} className="grid gap-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h3 id={headingId} className="text-lg font-semibold text-fg-primary">{t('title')}</h3>
        {canEdit && doc.hasMarkdown ? (
          <Button size="sm" variant="secondary" onClick={download} loading={downloading} leading={<Download {...ICON} />}>{t('downloadMarkdown')}</Button>
        ) : null}
      </div>
      <Tabs defaultValue="summary">
        <TabsList aria-label={t('tabs')}>
          <TabsTrigger value="summary">{t('tabSummary')}</TabsTrigger>
          {doc.chapters.length > 0 ? <TabsTrigger value="chapters">{t('tabChapters')}</TabsTrigger> : null}
          {segments.length > 0 ? <TabsTrigger value="transcript">{t('tabTranscript')}</TabsTrigger> : null}
          {doc.questions.length > 0 ? <TabsTrigger value="questions">{t('tabQuestions')}</TabsTrigger> : null}
          {doc.highlights.length > 0 ? <TabsTrigger value="highlights">{t('tabHighlights')}</TabsTrigger> : null}
        </TabsList>

        <TabsContent value="summary" className="grid gap-5">
          {summary.oneLine ? <p className="text-base font-medium text-fg-primary">{summary.oneLine}</p> : null}
          {summary.paragraph ? <p className="whitespace-pre-line text-sm text-fg-default">{summary.paragraph}</p> : null}
          {summary.detailed ? (
            <div className="grid gap-3">
              {expanded ? <p id={detailedId} className="whitespace-pre-line text-sm text-fg-default">{summary.detailed}</p> : null}
              <div>
                <Button size="sm" variant="ghost" aria-expanded={expanded} aria-controls={expanded ? detailedId : undefined} onClick={() => setExpanded((v) => !v)}>
                  {expanded ? t('showLess') : t('showMore')}
                </Button>
              </div>
            </div>
          ) : null}
          {doc.concepts.length > 0 ? (
            <div className="grid gap-3">
              <h4 className="text-sm font-semibold text-fg-primary">{t('concepts')}</h4>
              <ul aria-label={t('concepts')} className="grid gap-1">
                {doc.concepts.map((c, i) => (
                  <li key={`${c.term}-${i}`}>
                    <SeekButton sec={c.firstSeenSec} control={control}>
                      <span className="font-medium text-fg-primary">{c.term}</span>{c.definition ? <> — {c.definition}</> : null}
                    </SeekButton>
                  </li>
                ))}
              </ul>
            </div>
          ) : null}
        </TabsContent>

        {doc.chapters.length > 0 ? (
          <TabsContent value="chapters">
            <ol aria-label={t('chapters')} className="grid gap-1">
              {doc.chapters.map((c, i) => (
                <li key={`${c.index}-${c.startSec}`}>
                  <SeekButton sec={c.startSec} control={control} current={i === currentChapter}>
                    <span className="font-medium text-fg-primary">{c.title}</span>
                    {i === currentChapter ? <span className="sr-only"> {t('currentChapter')}</span> : null}
                    {c.summary ? <span className="block text-fg-muted">{c.summary}</span> : null}
                  </SeekButton>
                </li>
              ))}
            </ol>
          </TabsContent>
        ) : null}

        {segments.length > 0 ? (
          <TabsContent value="transcript" className="grid gap-4">
            <Input type="search" aria-label={t('transcriptFilter')} placeholder={t('transcriptFilter')} value={filter} onChange={(e) => setFilter(e.target.value)}
              leadingIcon={<Search {...ICON} />} />
            <p className="sr-only" role="status">{needle ? t('transcriptCount', { count: shown.length }) : ''}</p>
            {shown.length === 0 ? <p className="text-sm text-fg-muted">{t('transcriptEmpty', { query: filter.trim() })}</p> : (
              <ul aria-label={t('transcript')} className="grid max-h-[28rem] gap-1 overflow-y-auto">
                {shown.map((s, i) => <li key={`${s.start}-${i}`}><SeekButton sec={s.start} control={control}>{s.text}</SeekButton></li>)}
              </ul>
            )}
          </TabsContent>
        ) : null}

        {doc.questions.length > 0 ? (
          <TabsContent value="questions">
            <ul aria-label={t('questions')} className="grid gap-1">
              {doc.questions.map((q, i) => <li key={`${q.sec}-${i}`}><SeekButton sec={q.sec} control={control}>{q.text}</SeekButton></li>)}
            </ul>
          </TabsContent>
        ) : null}

        {doc.highlights.length > 0 ? (
          <TabsContent value="highlights">
            <ul aria-label={t('highlights')} className="grid gap-1">
              {doc.highlights.map((h, i) => (
                <li key={`${h.sec}-${i}`}>
                  <SeekButton sec={h.sec} control={control}>
                    <span className="font-medium text-fg-primary">{h.title}</span>
                    {h.why ? <span className="block text-fg-muted">{h.why}</span> : null}
                  </SeekButton>
                </li>
              ))}
            </ul>
          </TabsContent>
        ) : null}
      </Tabs>
    </section>
  );
}
