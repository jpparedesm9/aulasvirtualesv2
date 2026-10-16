'use client';
import { Lock } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { Photo } from '@/lib/landing/media';
import { initials } from '@/lib/landing/slug';
import { cn } from '@/lib/utils/cn';

export const BRANDS = [
  { id: 'iris', label: 'colorIris' },
  { id: 'leaf', label: 'colorGreen' },
  { id: 'coral', label: 'colorCoral' },
  { id: 'sky', label: 'colorBlue' },
] as const;
export type Brand = (typeof BRANDS)[number]['id'];

interface Props {
  /** Nombre escrito (vacío → nombre de ejemplo). */
  name: string;
  /** Dirección completa del campus (`slug.dominio`). */
  host: string;
  brand: Brand;
  onBrandChange: (b: Brand) => void;
  cover: Photo | null;
  className?: string;
}

/**
 * El campus de muestra del hero: una ventana de navegador con la portada pública tal como quedaría (cabecera con el monograma y el
 * nombre, portada, catálogo con tres cursos) que se arma con lo que la persona escribe y con el color de marca elegido.
 * Es una demostración: nada es interactivo salvo el selector de color. El acento se reasigna con `data-brand` (tailwind.css).
 */
export function CampusPreview({ name, host, brand, onBrandChange, cover, className }: Props) {
  const t = useTranslations('landing');
  const shown = name.trim() || t('previewFallbackName');
  const courses = [
    { title: t('miniCourse1'), label: t('miniPublished'), tone: 'bg-status-success-soft text-status-success-fg' },
    { title: t('miniCourse2'), label: t('miniScheduled'), tone: 'bg-status-info-soft text-status-info-fg' },
    { title: t('miniCourse3'), label: t('miniDraft'), tone: 'bg-fill-subtle text-fg-muted' },
  ];
  const nav = [t('previewNavCourses'), t('previewNavCalendar'), t('previewNavCommunity')];

  return (
    <div data-brand={brand} className={cn('grid gap-5', className)}>
      <div role="group" aria-label={t('previewLabel')} className="overflow-hidden rounded-xl bg-bg-surface shadow-xl ring-1 ring-inset ring-border-default">
        {/* Barra de direcciones: la dirección real que tendrá el campus. */}
        <div className="flex h-10 items-center gap-4 border-b border-border-subtle bg-bg-sunken px-5">
          <Lock aria-hidden className="size-icon-sm shrink-0 text-fg-subtle" />
          <span className="truncate font-mono text-xs text-fg-muted">{host}</span>
        </div>

        {/* Cabecera del campus: monograma, nombre y menú. */}
        <div className="flex h-12 items-center gap-4 border-b border-border-subtle px-5 sm:px-6">
          <span aria-hidden className="grid size-7 shrink-0 place-items-center rounded-sm bg-accent text-2xs font-semibold text-fg-on-brand transition-colors duration-200">{initials(shown)}</span>
          <span className="min-w-0 truncate text-sm font-semibold text-fg-primary">{shown}</span>
          <ul aria-hidden className="ml-auto hidden items-center gap-6 text-xs text-fg-muted sm:flex">
            {nav.map((n) => <li key={n}>{n}</li>)}
          </ul>
          <span aria-hidden className="ml-auto rounded-sm bg-accent px-4 py-2 text-2xs font-medium text-fg-on-brand transition-colors duration-200 sm:ml-0">{t('previewNavEnter')}</span>
        </div>

        {/* Portada: foto (o arte del tema) con el nombre encima. */}
        <div className="relative aspect-[3/1] overflow-hidden bg-accent-soft transition-colors duration-200">
          {cover ? (
            <img src={cover.src} alt="" width={cover.width} height={cover.height} fetchPriority="high" className="size-full object-cover object-[50%_30%]" />
          ) : (
            <svg aria-hidden viewBox="0 0 600 200" preserveAspectRatio="xMidYMid slice" className="size-full">
              {Array.from({ length: 7 }, (_, i) => <line key={i} x1="0" x2="600" y1={28 + i * 28} y2={28 + i * 28} className="stroke-accent/20" strokeWidth="1.5" />)}
              <line x1="64" x2="64" y1="0" y2="200" className="stroke-accent/45" strokeWidth="2" />
              <circle cx="500" cy="70" r="40" className="fill-accent" />
            </svg>
          )}
          <div className="absolute inset-x-0 bottom-0 grid gap-1 bg-linear-to-t from-black/65 to-transparent px-5 pb-5 pt-10 text-white sm:px-6">
            <span className="truncate font-serif text-xl font-medium leading-tight tracking-tight sm:text-2xl">{shown}</span>
            <span className="text-xs text-white/80">{t('previewTagline')}</span>
          </div>
        </div>

        {/* Catálogo. */}
        <div className="grid gap-5 p-5 sm:p-6">
          <div className="flex items-baseline justify-between gap-4">
            <span className="text-sm font-semibold text-fg-primary">{t('previewCatalog')}</span>
            <span className="text-xs text-fg-muted">{t('previewCatalogPath')}</span>
          </div>
          <ul className="grid grid-cols-3 gap-4 sm:gap-5">
            {courses.map((c, i) => (
              <li key={c.title} className="grid content-start gap-3 rounded-md bg-bg-sunken p-3 ring-1 ring-inset ring-border-subtle">
                <span aria-hidden className="relative aspect-[16/10] overflow-hidden rounded-sm bg-accent-soft transition-colors duration-200">
                  <span className={cn('absolute size-10 rounded-full bg-accent/70 transition-colors duration-200', i === 0 ? '-right-3 -top-3' : i === 1 ? '-bottom-4 left-3' : 'right-4 top-2 size-6')} />
                </span>
                <span className="truncate text-xs font-medium text-fg-primary">{c.title}</span>
                <span className={cn('justify-self-start rounded-full px-3 py-1 text-2xs font-medium', c.tone)}>{c.label}</span>
              </li>
            ))}
          </ul>
        </div>
      </div>

      {/* Color de marca: el único control de la demostración. */}
      <div className="flex items-center gap-5">
        <span id="brand-color-label" className="text-sm text-fg-muted">{t('brandColor')}</span>
        <div role="radiogroup" aria-labelledby="brand-color-label" className="ml-auto flex">
          {BRANDS.map((b) => (
            <button key={b.id} type="button" role="radio" aria-checked={brand === b.id} aria-label={t(b.label)} data-brand={b.id} onClick={() => onBrandChange(b.id)}
              className="grid size-control place-items-center rounded-full focus-visible:focus-ring">
              <span className={cn('size-icon-lg rounded-full bg-accent transition-shadow duration-150',
                brand === b.id ? 'ring-2 ring-accent ring-offset-2 ring-offset-bg-app' : 'ring-1 ring-inset ring-black/10')} />
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}
