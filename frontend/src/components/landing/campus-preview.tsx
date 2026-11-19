'use client';
import { CalendarDays, Lock, MessageSquare, Video } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { KeyboardEvent } from 'react';
import { SiteArt } from '@/components/site/art';
import type { Photo } from '@/lib/landing/media';
import type { SiteStyle } from '@/lib/site/styles';
import { initials } from '@/lib/landing/slug';
import { cn } from '@/lib/utils/cn';

/**
 * Los colores de la demostración: cada uno es un color de marca y el motivo de portada de ese tema del producto (`SiteArt`), como en una
 * institución real que todavía no subió su foto. El verde de la plataforma va primero y es el que arranca.
 */
export const BRANDS = [
  { id: 'leaf', label: 'colorGreen', art: 'campus', align: 'center' },
  { id: 'iris', label: 'colorIris', art: 'aurora', align: 'bottom' },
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
 * El campus de muestra del hero: una ventana de navegador con lo que ve un estudiante al entrar a su institución, con la estructura de
 * la aplicación (cabecera con la marca de la institución, menú, portada, «continúa donde lo dejaste» con avance por curso, la próxima
 * clase en vivo y la comunidad). Se arma con lo que la persona escribe y con el color elegido (`data-brand`, tailwind.css). Es una vista de
 * ejemplo con datos de muestra: nada de la ventana es interactivo; el único control es el selector de color, que sí cambia el acento.
 * El selector es un grupo de opciones con flechas (patrón radiogroup): una sola parada de tabulador y Inicio/Fin.
 */
export function CampusPreview({ name, host, brand, onBrandChange, cover, className }: Props) {
  const t = useTranslations('landing');
  const shown = name.trim() || t('previewFallbackName');
  const theme = BRANDS.find((b) => b.id === brand) ?? BRANDS[0];
  const nav = [t('previewNavHome'), t('previewNavCourses'), t('previewNavCalendar'), t('previewNavCommunity')];
  // Dos cursos con avance (anchos fijos por clase: la CSP no admite `style` en línea).
  const courses = [
    { title: t('miniCourse1'), meta: t('miniMeta1'), pct: 64, bar: 'w-[64%]' },
    { title: t('miniCourse2'), meta: t('miniMeta2'), pct: 28, bar: 'w-[28%]' },
  ];

  const onKey = (e: KeyboardEvent<HTMLButtonElement>, i: number) => {
    const last = BRANDS.length - 1;
    const next = e.key === 'ArrowRight' || e.key === 'ArrowDown' ? (i === last ? 0 : i + 1) : e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? (i === 0 ? last : i - 1) : e.key === 'Home' ? 0 : e.key === 'End' ? last : null;
    if (next === null) return;
    e.preventDefault();
    onBrandChange(BRANDS[next]!.id);
    (e.currentTarget.parentElement?.children[next] as HTMLElement | undefined)?.focus();
  };

  return (
    <div className={cn('grid gap-5', className)}>
      <div data-brand={brand}>
        <div role="group" aria-label={t('previewLabel')} className="overflow-hidden rounded-xl bg-bg-surface text-fg-default shadow-xl ring-1 ring-black/10">
          {/* Barra de direcciones: la dirección real que tendrá el campus. */}
          <div className="flex h-10 items-center border-b border-border-subtle bg-bg-sunken px-5">
            <span className="mx-auto flex min-w-0 items-center gap-3 rounded-full bg-bg-surface px-5 py-1 ring-1 ring-inset ring-border-subtle">
              <Lock aria-hidden className="size-3 shrink-0 text-fg-muted" />
              <span className="truncate font-mono text-xs text-fg-muted">{host}</span>
            </span>
          </div>

          {/* Cabecera del campus: marca de la institución y menú. */}
          <div className="flex h-12 items-center gap-4 border-b border-border-subtle px-5 sm:px-6">
            <span aria-hidden className="grid size-7 shrink-0 place-items-center rounded-sm bg-accent text-2xs font-semibold text-fg-on-brand transition-colors duration-250">{initials(shown)}</span>
            <span className="min-w-0 truncate text-sm font-semibold text-fg-primary">{shown}</span>
            <ul aria-hidden className="ml-auto hidden items-center gap-5 text-xs text-fg-muted sm:flex">
              {nav.map((n, i) => <li key={n} className={cn(i === 0 && 'font-medium text-fg-primary')}>{n}</li>)}
            </ul>
            <span aria-hidden className="ml-auto grid size-6 shrink-0 place-items-center rounded-full bg-accent-soft text-2xs font-semibold text-fg-link transition-colors duration-250 sm:ml-2">A</span>
          </div>

          <div className="grid gap-5 p-5 sm:grid-cols-[minmax(0,1fr)_minmax(0,13rem)] sm:p-6">
            <div className="grid min-w-0 content-start gap-5">
              {/* Portada: foto (o arte del tema) con el nombre encima. */}
              <div className="relative aspect-[3/1] overflow-hidden rounded-lg bg-accent-soft transition-colors duration-250 sm:aspect-[7/2]">
                {cover ? (
                  <img src={cover.src} alt="" width={cover.width} height={cover.height} fetchPriority="high" className="size-full object-cover object-[50%_30%]" />
                ) : (
                  <div key={theme.art} className="absolute inset-0 animate-in fade-in-0 fill-mode-both duration-250 ease-out-strong">
                    <SiteArt style={theme.art} seed="campus-de-muestra" align={theme.align} className="transition-colors duration-250" />
                  </div>
                )}
                <div className="absolute inset-x-0 bottom-0 grid gap-0.5 bg-linear-to-t from-black/65 to-transparent px-5 pb-4 pt-8 text-white">
                  <span className="truncate font-display text-lg font-semibold leading-tight tracking-tight">{shown}</span>
                </div>
              </div>

              <div className="grid gap-3">
                <span className="text-sm font-semibold text-fg-primary">{t('previewContinue')}</span>
                <ul className="grid gap-3">
                  {courses.map((c) => (
                    <li key={c.title} className="grid gap-2 rounded-lg bg-bg-surface p-4 ring-1 ring-inset ring-border-subtle">
                      <span className="flex items-baseline justify-between gap-4">
                        <span className="truncate text-xs font-semibold text-fg-primary">{c.title}</span>
                        <span className="shrink-0 text-2xs text-fg-muted">{c.meta}</span>
                      </span>
                      <span className="h-1.5 overflow-hidden rounded-full bg-fill-subtle-hover"><span className={cn('block h-full rounded-full bg-accent transition-colors duration-250', c.bar)} /></span>
                      <span className="text-2xs tabular-nums text-fg-muted">{t('previewProgress', { n: c.pct })}</span>
                    </li>
                  ))}
                </ul>
              </div>
            </div>

            <div className="grid min-w-0 content-start gap-3">
              <div className="grid gap-3 rounded-lg bg-accent-soft p-4 transition-colors duration-250">
                <span className="flex items-center gap-3 text-xs font-semibold text-fg-primary"><Video aria-hidden className="size-icon-sm text-fg-link" />{t('previewLive')}</span>
                <span className="text-xs text-fg-default">{t('miniCourse1')}</span>
                <span className="flex items-center gap-3 text-2xs text-fg-muted"><CalendarDays aria-hidden className="size-icon-sm" />{t('previewLiveWhen')}</span>
                <span className="inline-flex h-8 items-center justify-center rounded-md bg-accent px-5 text-xs font-medium text-fg-on-brand transition-colors duration-250">{t('previewJoin')}</span>
              </div>
              <div className="hidden gap-2 rounded-lg p-4 ring-1 ring-inset ring-border-subtle sm:grid">
                <span className="flex items-center gap-3 text-xs font-semibold text-fg-primary"><MessageSquare aria-hidden className="size-icon-sm text-fg-link" />{t('previewCommunityTitle')}</span>
                <span className="text-xs text-fg-default">{t('previewPost')}</span>
                <span className="text-2xs text-fg-muted">{t('previewPostMeta')}</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      {/* Color de marca: el único control de la demostración. */}
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-white">
        <span id="brand-color-label" className="text-sm font-medium">{t('brandColor')}</span>
        <div role="radiogroup" aria-labelledby="brand-color-label" className="flex">
          {BRANDS.map((b, i) => (
            <button key={b.id} type="button" role="radio" aria-checked={brand === b.id} aria-label={t(b.label)} data-brand={b.id} tabIndex={brand === b.id ? 0 : -1}
              onClick={() => onBrandChange(b.id)} onKeyDown={(e) => onKey(e, i)}
              className="grid size-control place-items-center rounded-full focus-visible:focus-ring-inverse">
              <span className={cn('size-icon-lg rounded-full border border-white/40 bg-accent ring-2 ring-offset-2 ring-offset-forest-600 transition-shadow duration-150', brand === b.id ? 'ring-white' : 'ring-white/30')} />
            </button>
          ))}
        </div>
        <span className="text-xs text-forest-200 sm:ml-auto">{t('previewNote')}</span>
      </div>
    </div>
  );
}
