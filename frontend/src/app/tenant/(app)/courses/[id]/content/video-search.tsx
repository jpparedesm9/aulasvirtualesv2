'use client';
import { Search } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Alert, Button, Input } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import type { VideoSearchHit } from '@/lib/api/types';
import { learnHref } from '@/lib/material/classroom';
import { searchCourseVideos } from '@/lib/material/knowledge';
import { formatSecond } from '@/lib/video-comments/time';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const MAX_QUERY = 200;
const KINDS = new Set(['transcript', 'visual', 'chapter', 'summary', 'concept']);

type State = { status: 'idle' } | { status: 'loading'; query: string } | { status: 'done'; query: string; hits: VideoSearchHit[] } | { status: 'error'; message: string };

/**
 * «Buscar en los vídeos» (spec VIDEO_SERVICE §3.9): búsqueda semántica sobre lo que se dice y se ve en los vídeos del curso. Cada búsqueda
 * cuesta un embedding en el servidor, así que solo se lanza al enviar (Intro o el botón), nunca por pulsación. Un resultado abre el aula
 * en ese ítem y ese segundo (`?item=&t=`, que el aula pasa al reproductor como `initialTime`/`start`).
 */
export function VideoSearch({ courseId, preview = false }: { courseId: string; preview?: boolean }) {
  const t = useTranslations('videoKnowledge');
  const router = useRouter();
  const resultsId = useId();
  const [query, setQuery] = useState('');
  const [state, setState] = useState<State>({ status: 'idle' });

  const errorMessage = (e: unknown) => {
    // 503 SERVICE_BUSY es el servidor saturado (ADR-0129), no un vídeo sin transcribir: cae al error genérico.
    if (isApiError(e) && e.status === 503 && e.code !== 'SERVICE_BUSY') return t('searchNotReady');
    if (isApiError(e) && e.status === 429) return t('searchRateLimited');
    if (isApiError(e) && (e.status === 422 || e.status === 400)) return t('searchInvalid');
    return t('searchError');
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const q = query.trim();
    if (!q || state.status === 'loading') return;
    if (q.length > MAX_QUERY) { setState({ status: 'error', message: t('searchInvalid') }); return; }
    setState({ status: 'loading', query: q });
    try {
      setState({ status: 'done', query: q, hits: await searchCourseVideos(courseId, q) });
    } catch (err) {
      setState({ status: 'error', message: errorMessage(err) });
    }
  };
  const open = (hit: VideoSearchHit) => router.push(learnHref(courseId, { item: hit.itemId, t: String(Math.max(0, Math.floor(hit.startSec))), preview }));

  return (
    <div className="grid gap-4">
      <form role="search" aria-label={t('searchLabel')} onSubmit={submit} className="flex flex-wrap items-center gap-3">
        <div className="min-w-0 flex-1 basis-60">
          <Input type="search" aria-label={t('searchLabel')} placeholder={t('searchPlaceholder')} value={query} maxLength={MAX_QUERY}
          aria-controls={state.status === 'done' ? resultsId : undefined} onChange={(e) => setQuery(e.target.value)} leadingIcon={<Search {...ICON} />} />
        </div>
        <Button type="submit" variant="secondary" loading={state.status === 'loading'}>{t('searchSubmit')}</Button>
      </form>
      <div role="status" aria-live="polite" className="grid gap-3">
        {state.status === 'loading' ? <span className="sr-only">{t('searching')}</span> : null}
        {state.status === 'error' ? <Alert tone="info">{state.message}</Alert> : null}
        {state.status === 'done' && state.hits.length === 0 ? <p className="text-sm text-fg-muted">{t('searchEmpty', { query: state.query })}</p> : null}
      </div>
      {state.status === 'done' && state.hits.length > 0 ? (
        <ul id={resultsId} aria-label={t('searchResults')} className="grid gap-2">
          {state.hits.map((hit) => (
            <li key={hit.chunkId}>
              {/* Texto escrito por un modelo o transcrito: siempre como texto plano. */}
              <button type="button" onClick={() => open(hit)}
                className="grid w-full gap-1 rounded-lg border border-border-subtle bg-bg-surface px-4 py-3 text-left transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring">
                <span className="flex flex-wrap items-baseline gap-x-3 gap-y-1 text-sm">
                  <span className="font-medium text-fg-primary">{hit.itemTitle}</span>
                  <span className="tabular-nums text-fg-link">{formatSecond(hit.startSec)}</span>
                  {KINDS.has(hit.kind) ? <span className="text-xs text-fg-muted">{t(`kind${hit.kind}`)}</span> : null}
                </span>
                <span className="line-clamp-3 break-words text-sm text-fg-default">{hit.snippet}</span>
              </button>
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}
