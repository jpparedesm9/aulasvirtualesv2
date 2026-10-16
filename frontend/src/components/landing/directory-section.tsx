'use client';
import { Search } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { filterDirectory, type DirectoryFilter, type DirectoryItem } from '@/lib/landing/directory';
import { initials } from '@/lib/landing/slug';
import { cn } from '@/lib/utils/cn';
import { FocusLink } from './landing-nav';

const PAGE = 12;
const FILTERS: readonly { id: DirectoryFilter; key: 'dirAll' | 'dirSchool' | 'dirCompany' | 'dirGeneral' }[] = [
  { id: 'all', key: 'dirAll' },
  { id: 'SCHOOL', key: 'dirSchool' },
  { id: 'COMPANY', key: 'dirCompany' },
  { id: 'GENERAL', key: 'dirGeneral' },
];
/** El monograma rota entre los colores de marca del sistema (solo decoración de las tarjetas sin portada ni logo). */
const TONES = ['iris', 'leaf', 'coral', 'sky'] as const;
const BOX = 'rounded-xl bg-bg-surface p-7 ring-1 ring-inset ring-border-subtle';

/** Directorio público con búsqueda y filtros. Estados: con resultados, sin resultados, vacío (sin instituciones) y error del servidor. */
export function DirectorySection({ items, error }: { items: DirectoryItem[]; error: boolean }) {
  const t = useTranslations('landing');
  const router = useRouter();
  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState<DirectoryFilter>('all');
  const [shown, setShown] = useState(PAGE);

  if (error) {
    return (
      <div role="alert" className={cn(BOX, 'flex flex-wrap items-center gap-6')}>
        <div className="grid min-w-64 flex-1 gap-1">
          <span className="text-base font-semibold text-fg-primary">{t('dirErrorTitle')}</span>
          <span className="text-sm text-fg-muted">{t('dirErrorText')}</span>
        </div>
        <button type="button" onClick={() => router.refresh()} className="h-control rounded-md bg-fill-strong px-6 text-sm font-medium text-fg-on-strong hover:bg-fill-strong-hover focus-visible:focus-ring">{t('retry')}</button>
      </div>
    );
  }

  if (items.length === 0) {
    return (
      <div className={cn(BOX, 'grid items-center gap-8 p-8 sm:p-10 lg:grid-cols-2')}>
        <div className="grid justify-items-start gap-4">
          <span className="font-display text-2xl font-semibold tracking-tight text-fg-primary">{t('dirEmptyTitle')}</span>
          <span className="text-base leading-relaxed text-fg-muted">{t('dirEmptyText')}</span>
          <FocusLink className="mt-3 inline-flex h-control-lg items-center rounded-lg bg-accent px-7 text-sm font-medium text-fg-on-brand hover:bg-accent-hover focus-visible:focus-ring">{t('cta')}</FocusLink>
        </div>
        <div aria-hidden className="grid grid-cols-3 gap-5">
          {[0, 1, 2].map((n) => <div key={n} className="aspect-square rounded-lg border-2 border-dashed border-border-default" />)}
        </div>
      </div>
    );
  }

  const results = filterDirectory(items, filter, query);
  const visible = results.slice(0, shown);
  const reset = () => { setQuery(''); setFilter('all'); setShown(PAGE); };

  return (
    <div className="grid gap-8">
      <div className="flex flex-wrap items-center gap-5">
        <div className="relative min-w-64 max-w-md flex-1 basis-72">
          <Search aria-hidden className="pointer-events-none absolute left-5 top-1/2 size-icon -translate-y-1/2 text-fg-subtle" />
          <input type="search" aria-label={t('dirSearch')} placeholder={t('dirSearchPlaceholder')} value={query} autoComplete="off"
            onChange={(e) => { setQuery(e.target.value); setShown(PAGE); }}
            className="h-control-lg w-full rounded-lg border border-border-strong bg-bg-surface pl-9 pr-5 text-sm text-fg-primary placeholder:text-fg-subtle focus-visible:focus-ring" />
        </div>
        <div role="group" aria-label={t('dirFilterLabel')} className="flex flex-wrap gap-3">
          {FILTERS.map((f) => (
            <button key={f.id} type="button" aria-pressed={filter === f.id} onClick={() => { setFilter(f.id); setShown(PAGE); }}
              className={cn('h-control rounded-full px-6 text-sm font-medium transition-[background-color,transform] duration-150 ease-out-strong focus-visible:focus-ring active:scale-[0.97]',
                filter === f.id ? 'bg-fill-strong text-fg-on-strong' : 'bg-bg-surface text-fg-default ring-1 ring-inset ring-border-default hover:bg-fill-subtle')}>
              {t(f.key)}
            </button>
          ))}
        </div>
      </div>

      <p aria-live="polite" className="text-sm text-fg-muted">{t('dirCount', { count: results.length })}</p>

      {results.length === 0 ? (
        <div role="status" className={cn(BOX, 'flex flex-wrap items-center justify-between gap-5')}>
          <span className="text-base text-fg-default">{t('dirNoResults', { query: query.trim() || t(FILTERS.find((f) => f.id === filter)!.key) })}</span>
          <button type="button" onClick={reset} className="h-control rounded-md bg-fill-subtle px-6 text-sm font-medium text-fg-primary hover:bg-fill-subtle-hover focus-visible:focus-ring">{t('dirClear')}</button>
        </div>
      ) : (
        <ul className="grid grid-cols-1 gap-6 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
          {visible.map((i, n) => (
            <li key={i.hostname}>
              <a href={`https://${i.hostname}`} rel="noopener"
                className="flex h-full flex-col overflow-hidden rounded-xl bg-bg-surface shadow-sm ring-1 ring-inset ring-border-subtle transition-[transform,box-shadow] duration-150 ease-out-strong hover:-translate-y-0.5 hover:shadow-lg focus-visible:focus-ring active:scale-[0.98] motion-reduce:hover:translate-y-0">
                <div data-brand={TONES[n % TONES.length]} className="grid h-32 place-items-center bg-accent-soft">
                  {i.coverUrl ? (
                    <img src={i.coverUrl} alt="" loading="lazy" className="size-full object-cover" />
                  ) : i.logoUrl ? (
                    <span className="grid size-avatar-xl place-items-center rounded-lg bg-bg-surface shadow-sm"><img src={i.logoUrl} alt="" loading="lazy" className="size-icon-lg object-contain" /></span>
                  ) : (
                    <span aria-hidden className="font-display text-4xl font-semibold tracking-tighter text-accent">{initials(i.name)}</span>
                  )}
                </div>
                <div className="flex flex-1 flex-col gap-3 p-6">
                  <span className="text-base font-semibold leading-snug text-fg-primary">{i.name}</span>
                  <span className="text-sm text-fg-muted">
                    {[t(`dirKind${i.kind}`), i.city, i.courseCount != null ? t('dirCourses', { count: i.courseCount }) : null].filter(Boolean).join(', ')}
                  </span>
                  <span className="mt-auto truncate pt-3 font-mono text-xs text-fg-subtle">{i.hostname}</span>
                </div>
              </a>
            </li>
          ))}
        </ul>
      )}

      {results.length > shown ? (
        <div className="flex justify-center">
          <button type="button" onClick={() => setShown((n) => n + PAGE)}
            className="h-control-lg rounded-lg bg-bg-surface px-7 text-sm font-medium text-fg-primary ring-1 ring-inset ring-border-default transition-[background-color,transform] duration-150 ease-out-strong hover:bg-fill-subtle focus-visible:focus-ring active:scale-[0.97]">
            {t('dirMore')}
          </button>
        </div>
      ) : null}
    </div>
  );
}
