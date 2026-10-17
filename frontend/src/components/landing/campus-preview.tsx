'use client';
import { Lock } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { SiteArt } from '@/components/site/art';
import type { Photo } from '@/lib/landing/media';
import type { SiteStyle } from '@/lib/site/styles';
import { initials } from '@/lib/landing/slug';
import { cn } from '@/lib/utils/cn';

/**
 * Los cuatro temas de la demostración: cada uno es un color de marca y el motivo de portada de ese tema del producto (`SiteArt`), como en
 * una institución real que todavía no subió su foto. Así la portada del campus de muestra cambia con el color y nunca es una foto ajena.
 */
export const BRANDS = [
  { id: 'iris', label: 'colorIris', art: 'aurora', align: 'bottom' },
  { id: 'leaf', label: 'colorGreen', art: 'campus', align: 'center' },
  { id: 'coral', label: 'colorCoral', art: 'sunset', align: 'bottom' },
  { id: 'sky', label: 'colorBlue', art: 'slate', align: 'bottom' },
] as const satisfies readonly { id: string; label: string; art: SiteStyle; align: 'center' | 'bottom' }[];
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
 * El campus de muestra del hero sobre un escenario con el color de marca: una ventana de navegador con la portada pública tal como
 * quedaría (cabecera con el monograma y el nombre, portada con el arte del tema o la foto real, catálogo con tres cursos) que se arma con
 * lo que la persona escribe y con el color elegido. Es una demostración: nada es interactivo salvo el selector de color. El acento se reasigna con `data-brand`
 * (tailwind.css) y tiñe también el escenario.
 */
export function CampusPreview({ name, host, brand, onBrandChange, cover, className }: Props) {
  const t = useTranslations('landing');
  const shown = name.trim() || t('previewFallbackName');
  const theme = BRANDS.find((b) => b.id === brand) ?? BRANDS[0];
  // El catálogo público tal como lo ve un visitante: título y datos del curso (los estados «borrador/programado» son del panel de administración).
  const courses = [
    { title: t('miniCourse1'), tag: t('miniTag1'), meta: t('miniMeta1') },
    { title: t('miniCourse2'), tag: t('miniTag2'), meta: t('miniMeta2') },
    { title: t('miniCourse3'), tag: t('miniTag3'), meta: t('miniMeta3') },
  ];
  const nav = [t('previewNavCourses'), t('previewNavCalendar'), t('previewNavCommunity')];

  return (
    <div data-brand={brand} className={cn('grid gap-6 rounded-2xl bg-accent-soft p-5 transition-colors duration-250 sm:p-8 lg:p-10', className)}>
      <div role="group" aria-label={t('previewLabel')} className="overflow-hidden rounded-xl bg-bg-surface shadow-xl ring-1 ring-inset ring-border-default">
        {/* Barra de direcciones: la dirección real que tendrá el campus. */}
        <div className="flex h-10 items-center gap-4 border-b border-border-subtle bg-bg-sunken px-5">
          <span className="mx-auto flex min-w-0 items-center gap-3 rounded-full bg-bg-surface px-5 py-1 ring-1 ring-inset ring-border-subtle">
            <Lock aria-hidden className="size-3 shrink-0 text-fg-muted" />
            <span className="truncate font-mono text-xs text-fg-muted">{host}</span>
          </span>
        </div>

        {/* Cabecera del campus: monograma, nombre y menú. */}
        <div className="flex h-12 items-center gap-4 border-b border-border-subtle px-5 sm:px-6">
          <span aria-hidden className="grid size-7 shrink-0 place-items-center rounded-sm bg-accent text-2xs font-semibold text-fg-on-brand transition-colors duration-250">{initials(shown)}</span>
          <span className="min-w-0 truncate text-sm font-semibold text-fg-primary">{shown}</span>
          <ul aria-hidden className="ml-auto hidden items-center gap-6 text-xs text-fg-muted sm:flex">
            {nav.map((n) => <li key={n}>{n}</li>)}
          </ul>
          <span aria-hidden className="ml-auto rounded-sm bg-accent px-4 py-2 text-2xs font-medium text-fg-on-brand transition-colors duration-250 sm:ml-0">{t('previewNavEnter')}</span>
        </div>

        {/* Portada: foto (o arte del tema) con el nombre encima. */}
        <div className="relative aspect-[3/1] overflow-hidden bg-accent-soft transition-colors duration-250">
          {cover ? (
            <img src={cover.src} alt="" width={cover.width} height={cover.height} fetchPriority="high" className="size-full object-cover object-[50%_30%]" />
          ) : (
            <div key={theme.art} className="absolute inset-0 animate-in fade-in-0 fill-mode-both duration-250 ease-out-strong">
              <SiteArt style={theme.art} seed="campus-de-muestra" align={theme.align} className="transition-colors duration-250" />
            </div>
          )}
          <div className="absolute inset-x-0 bottom-0 grid gap-1 bg-linear-to-t from-black/65 to-transparent px-5 pb-5 pt-10 text-white sm:px-6">
            <span className="truncate font-display text-xl font-semibold leading-tight tracking-tight sm:text-2xl">{shown}</span>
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
            {/* Tarjetas con la forma de `CourseCard` (portada en degradado y etiqueta en mayúsculas), en el color de marca. */}
            {courses.map((c) => (
              <li key={c.title} className="grid content-start overflow-hidden rounded-md bg-bg-surface shadow-xs ring-1 ring-inset ring-border-subtle">
                <span aria-hidden className="relative block aspect-[16/9] bg-linear-to-br from-accent-soft to-accent transition-colors duration-250">
                  <span className="absolute left-3 top-3 hidden max-w-[calc(100%-1.5rem)] truncate rounded-full bg-white/95 px-3 py-0.5 text-2xs font-semibold uppercase tracking-wide text-accent transition-colors duration-250 sm:block">{c.tag}</span>
                </span>
                <span className="grid gap-1 px-4 pb-4 pt-3">
                  <span className="truncate text-xs font-semibold text-fg-primary">{c.title}</span>
                  <span className="truncate text-2xs text-fg-muted">{c.meta}</span>
                </span>
              </li>
            ))}
          </ul>
        </div>
      </div>

      {/* Color de marca: el único control de la demostración. */}
      <div className="flex items-center gap-5 max-lg:hidden">
        <span id="brand-color-label" className="text-sm font-medium text-fg-primary">{t('brandColor')}</span>
        <div role="radiogroup" aria-labelledby="brand-color-label" className="ml-auto flex">
          {BRANDS.map((b) => (
            <button key={b.id} type="button" role="radio" aria-checked={brand === b.id} aria-label={t(b.label)} data-brand={b.id} onClick={() => onBrandChange(b.id)}
              className="grid size-control place-items-center rounded-full focus-visible:focus-ring">
              <span className={cn('size-icon-lg rounded-full bg-accent transition-shadow duration-150',
                brand === b.id ? 'ring-2 ring-accent ring-offset-2 ring-offset-accent-soft' : 'ring-1 ring-inset ring-black/10')} />
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}
