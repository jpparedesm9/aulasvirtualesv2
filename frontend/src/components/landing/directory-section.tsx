'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Input } from '@/components/ui';
import { filterDirectory, type DirectoryFilter, type DirectoryItem } from '@/lib/landing/directory';
import { initials } from '@/lib/landing/slug';
import { cn } from '@/lib/utils/cn';

const PAGE = 12;
const FILTERS: readonly { id: DirectoryFilter; key: 'dirAll' | 'dirSchool' | 'dirCompany' | 'dirGeneral' }[] = [
  { id: 'all', key: 'dirAll' },
  { id: 'SCHOOL', key: 'dirSchool' },
  { id: 'COMPANY', key: 'dirCompany' },
  { id: 'GENERAL', key: 'dirGeneral' },
];

/** Directorio público: búsqueda por nombre o ciudad y filtro por tipo. Cada tarjeta lleva al subdominio de la institución. */
export function DirectorySection({ items }: { items: DirectoryItem[] }) {
  const t = useTranslations('landing');
  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState<DirectoryFilter>('all');
  const [shown, setShown] = useState(PAGE);

  const results = filterDirectory(items, filter, query);
  const visible = results.slice(0, shown);

  return (
    <div className="grid gap-9">
      <div className="flex flex-col gap-6 lg:flex-row lg:items-end lg:justify-between">
        <div className="grid w-full gap-4 lg:max-w-md">
          <label htmlFor="dir-q" className="text-sm font-medium text-fg-primary">{t('dirSearch')}</label>
          <Input id="dir-q" type="search" value={query} onChange={(e) => { setQuery(e.target.value); setShown(PAGE); }}
            placeholder={t('dirSearchPlaceholder')} autoComplete="off" />
        </div>
        <div className="flex flex-wrap gap-4" role="group" aria-label={t('dirFilterLabel')}>
          {FILTERS.map((f) => (
            <button key={f.id} type="button" aria-pressed={filter === f.id} onClick={() => { setFilter(f.id); setShown(PAGE); }}
              className={cn(
                'h-control rounded-full px-6 text-sm font-medium ring-1 ring-inset transition-[background-color,transform] duration-150 ease-out focus-visible:focus-ring active:scale-[0.97]',
                filter === f.id ? 'bg-fill-strong text-fg-on-strong ring-transparent' : 'bg-bg-surface text-fg-default ring-border-default hover:bg-fill-subtle',
              )}>
              {t(f.key)}
            </button>
          ))}
        </div>
      </div>

      <p aria-live="polite" className="text-sm text-fg-muted">{t('dirCount', { count: results.length })}</p>

      {results.length === 0 ? (
        <div className="grid gap-4 rounded-xl border border-dashed border-border-strong p-9">
          <p className="font-display text-xl font-semibold text-fg-primary">{t('dirEmptyTitle')}</p>
          <p className="text-fg-muted">{t('dirEmptyBody')}</p>
        </div>
      ) : (
        <ul className="grid grid-cols-1 gap-6 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
          {visible.map((i) => (
            <li key={i.hostname}>
              <a href={`https://${i.hostname}`} rel="noopener"
                className="group flex h-full flex-col gap-7 rounded-xl border border-border-subtle bg-bg-surface p-8 transition-[transform,box-shadow] duration-200 ease-out hover:-translate-y-1 hover:shadow-md focus-visible:focus-ring active:scale-[0.98]">
                {i.coverUrl ? (
                  <img src={i.coverUrl} alt="" loading="lazy" className="aspect-[16/9] w-full rounded-lg object-cover" />
                ) : i.logoUrl ? (
                  <img src={i.logoUrl} alt="" loading="lazy" className="size-avatar-xl rounded-lg object-contain" />
                ) : (
                  <span aria-hidden className="grid size-avatar-xl place-items-center rounded-lg bg-accent-soft font-display text-lg font-semibold text-accent">{initials(i.name)}</span>
                )}
                <span className="grid gap-3">
                  <span className="text-base font-semibold leading-snug text-fg-primary">{i.name}</span>
                  <span className="text-sm text-fg-muted">{t(`dirKind${i.kind}`)}{i.city ? ` · ${i.city}` : ''}</span>
                </span>
                {i.courseCount != null ? <span className="mt-auto font-mono text-xs text-fg-default">{t('dirCourses', { count: i.courseCount })}</span> : null}
              </a>
            </li>
          ))}
        </ul>
      )}

      {results.length > shown ? (
        <div className="flex justify-center">
          <button type="button" onClick={() => setShown((n) => n + PAGE)}
            className="h-control-lg rounded-full bg-bg-surface px-9 text-sm font-medium text-fg-primary ring-1 ring-inset ring-border-default transition-colors hover:bg-fill-subtle focus-visible:focus-ring active:scale-[0.97]">
            {t('dirMore')}
          </button>
        </div>
      ) : null}
    </div>
  );
}
