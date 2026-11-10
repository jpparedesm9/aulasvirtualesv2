'use client';
import { Search } from 'lucide-react';
import { AppLink } from '@/components/ui/app-link';
import { usePathname, useSearchParams } from 'next/navigation';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { AiPlanNotice } from '@/components/app/ai-plan-notice';
import { Alert, Badge, Button, EmptyState, Input, LoadMore, Skeleton } from '@/components/ui';
import { useMe } from '@/lib/api/hooks';
import { useSearch } from '@/lib/community/hooks';
import { similarityLevel, useSemanticSearch } from '@/lib/community/semantic';
import type { SearchHit } from '@/lib/community/types';
import { relativeTime } from '@/lib/utils/datetime';
import { useDebounced } from '../../use-debounced';

const MIN = 2;
const MAX = 100;

type Mode = 'words' | 'semantic';

/** `similarity`: rótulo de parecido (solo en la búsqueda por significado); en la de palabras no se pasa. */
function Hit({ courseId, hit, similarity }: { courseId: string; hit: SearchHit; similarity?: string }) {
  const t = useTranslations('community');
  const locale = useLocale();
  // Un acierto solo de título (`postId` nulo) y uno con mensaje apuntan al mismo tema.
  const href = `/courses/${encodeURIComponent(courseId)}/community/${encodeURIComponent(hit.topicId)}`;
  return (
    <li className="grid gap-3 rounded-xl border border-border-subtle bg-bg-surface p-6 transition-colors duration-150 hover:border-border-default motion-reduce:transition-none">
      <AppLink href={href} className={`break-words text-base font-medium hover:underline focus-visible:focus-ring ${hit.topicTitle ? 'text-fg-primary' : 'italic text-fg-muted'}`}>
        {hit.topicTitle ?? t('search.untitled')}
      </AppLink>
      {/* El fragmento es texto plano del servidor: se pinta como texto de React, nunca como HTML. */}
      {hit.snippet ? <p className="line-clamp-3 break-words text-sm text-fg-muted">{hit.snippet}</p> : null}
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-xs text-fg-muted">
        <Badge size="sm">{t(`categories.${hit.category}`)}</Badge>
        {similarity ? <Badge size="sm" tone="info">{similarity}</Badge> : null}
        <span>{t('wall.by', { name: hit.author?.name ?? t('author.deleted') })}</span>
        <span>{relativeTime(hit.createdAt, locale)}</span>
      </div>
    </li>
  );
}

function Results({ courseId, q }: { courseId: string; q: string }) {
  const t = useTranslations('community');
  const search = useSearch(courseId, q);
  const items = search.data?.pages.flatMap((p) => p.items) ?? [];
  if (search.isPending) return <div className="grid gap-4" role="status" aria-label={t('search.loading')}><Skeleton className="h-20" /><Skeleton className="h-20" /></div>;
  if (search.isError && !search.data) return <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void search.refetch()}>{t('wall.retry')}</Button>}>{t('errors.load')}</Alert>;
  if (items.length === 0) return <EmptyState illustration="search" title={t('search.empty')} />;
  return (
    <div className="grid gap-5">
      <ul className="grid gap-4" aria-label={t('search.results')}>{items.map((hit, i) => <Hit key={`${hit.topicId}:${hit.postId ?? 'title'}:${i}`} courseId={courseId} hit={hit} />)}</ul>
      {search.isFetchNextPageError ? <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void search.fetchNextPage()}>{t('wall.retry')}</Button>}>{t('errors.load')}</Alert> : null}
      <LoadMore hasNextPage={!!search.hasNextPage} isFetching={search.isFetchingNextPage} paused={search.isFetchNextPageError} onLoadMore={() => void search.fetchNextPage()} label={t('search.loadMore')} />
    </div>
  );
}

function SemanticResults({ courseId, q, onUseWords }: { courseId: string; q: string; onUseWords: () => void }) {
  const t = useTranslations('community');
  const search = useSemanticSearch(courseId, q, undefined, true);
  // Solo hace falta saber si puede administrar el plan cuando el estado es NOT_IN_PLAN (para ofrecer «Ver planes»).
  const canManage = useMe({ enabled: search.data?.status === 'NOT_IN_PLAN' }).data?.capabilities.includes('billing:manage') ?? false;
  if (search.isPending) return <div className="grid gap-4" role="status" aria-label={t('search.loading')}><Skeleton className="h-20" /><Skeleton className="h-20" /></div>;
  if (!search.data) return <Alert tone="danger" action={<Button size="sm" variant="secondary" loading={search.isFetching} onClick={() => void search.refetch()}>{t('wall.retry')}</Button>}>{t('errors.load')}</Alert>;
  const { items, status } = search.data;
  if (status === 'NOT_IN_PLAN') {
    // La búsqueda por palabras sigue disponible: el aviso no deja a la persona sin salida.
    return <AiPlanNotice canManage={canManage} message={t('search.notInPlan')}><Button size="sm" variant="secondary" onClick={onUseWords}>{t('search.useWords')}</Button></AiPlanNotice>;
  }
  if (status !== 'OK') {
    return <Alert tone="info" action={<Button size="sm" variant="secondary" onClick={onUseWords}>{t('search.useWords')}</Button>}>{t(status === 'NOT_READY' ? 'search.notReady' : 'search.unavailable')}</Alert>;
  }
  return (
    <div className="grid gap-5">
      {search.isError ? <Alert tone="warning" action={<Button size="sm" variant="secondary" onClick={() => void search.refetch()}>{t('wall.retry')}</Button>}>{t('search.staleError')}</Alert> : null}
      {items.length === 0 ? <EmptyState illustration="search" title={t('search.empty')} /> : (
        <ul className="grid gap-4" aria-label={t('search.results')}>
          {items.map((hit, i) => <Hit key={`${hit.topicId}:${hit.postId ?? 'title'}:${i}`} courseId={courseId} hit={hit} similarity={t(similarityLevel(hit.score) === 'strong' ? 'search.similarStrong' : 'search.similarSome')} />)}
        </ul>
      )}
    </div>
  );
}

/** Búsqueda en la comunidad: caja con retardo (2 a 100 caracteres), modo por palabras (paginado por cursor) o por significado (`?mode=semantic`). */
export function SearchView({ courseId }: { courseId: string }) {
  const t = useTranslations('community');
  const pathname = usePathname();
  const searchParams = useSearchParams();
  const mode: Mode = searchParams.get('mode') === 'semantic' ? 'semantic' : 'words';
  const [text, setText] = useState('');
  const q = useDebounced(text.trim());
  const typed = text.trim();
  const changeMode = (next: Mode) => {
    // `history.replaceState` lo integra Next (`useSearchParams` se actualiza) sin pasar por el servidor: la página no vuelve a comprobar sesión y acceso.
    window.history.replaceState(null, '', next === 'semantic' ? `${pathname}?mode=semantic` : pathname);
  };
  const useWords = () => {
    changeMode('words');
    // El botón «Buscar por palabras» desaparece al cambiar de modo: el foco pasa a la caja de búsqueda.
    document.getElementById('community-search')?.focus();
  };
  const ready = q.length >= MIN && typed.length >= MIN;
  return (
    <div className="grid gap-7">
      <header className="grid gap-4">
        <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{t('search.title')}</h1>
        <p className="text-sm text-fg-muted">{t('search.description')}</p>
      </header>
      <div className="grid gap-3">
        <div role="group" aria-label={t('search.modeLabel')} className="flex flex-wrap gap-3">
          {(['words', 'semantic'] as const).map((m) => (
            <Button key={m} size="sm" variant={mode === m ? 'primary' : 'secondary'} aria-pressed={mode === m} onClick={() => changeMode(m)}>
              {t(m === 'words' ? 'search.modeWords' : 'search.modeMeaning')}
            </Button>
          ))}
        </div>
        <label htmlFor="community-search" className="sr-only">{t('search.label')}</label>
        <Input id="community-search" type="search" value={text} maxLength={MAX} autoComplete="off" placeholder={t('search.placeholder')}
          leadingIcon={<Search strokeWidth={1.75} />} aria-describedby={typed.length < MIN ? 'community-search-hint' : undefined}
          onChange={(e) => setText(e.target.value)} />
        {typed.length < MIN ? <p id="community-search-hint" className="text-sm text-fg-muted">{t('search.tooShort')}</p> : null}
      </div>
      {ready ? (mode === 'semantic' ? <SemanticResults key={q} courseId={courseId} q={q} onUseWords={useWords} /> : <Results key={q} courseId={courseId} q={q} />) : null}
    </div>
  );
}
