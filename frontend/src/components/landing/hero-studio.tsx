'use client';
import { useTranslations } from 'next-intl';
import { useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Button, Input, Switch } from '@/components/ui';
import type { Photo } from '@/lib/landing/media';
import { initials } from '@/lib/landing/slug';
import { SLUG_STATUS_KEY, useSlugAvailability, type SlugStatus } from '@/lib/landing/use-slug-availability';
import { useNavigate } from '@/lib/nav/use-navigate';
import { cn } from '@/lib/utils/cn';
import { BRANDS, CampusPreview, type Brand } from './campus-preview';
import { InstitutionFinder } from './institution-finder';

export const DOT: Record<SlugStatus, string> = { idle: 'bg-neutral-300', short: 'bg-neutral-400', checking: 'bg-citrus-400', available: 'bg-status-success', taken: 'bg-status-danger', error: 'bg-status-warning' };
export const TEXT: Record<SlugStatus, string> = { idle: 'text-fg-muted', short: 'text-fg-muted', checking: 'text-fg-muted', available: 'text-status-success-fg', taken: 'text-status-danger-fg', error: 'text-status-warning-fg' };

interface Props {
  baseDomain: string;
  directoryEnabled: boolean;
  cover: Photo | null;
  /** Titular y entradilla (vienen del servidor con las traducciones). */
  intro: ReactNode;
  /** Nota bajo el formulario (p. ej. el tramo gratuito real). */
  note: string;
}

/**
 * Hero partido: a la izquierda el titular y el formulario de alta (nombre → dirección con disponibilidad real); a la derecha el campus
 * de muestra sobre su escenario de color, que se arma con lo escrito y con el color de marca elegido. Al enviar, lleva al asistente
 * de registro con los datos cargados. El interruptor del directorio solo aparece si el backend expone el directorio (`directoryEnabled`).
 * Bajo `lg` el campus completo queda debajo del pliegue, así que el formulario lleva su versión mínima (monograma, nombre y color).
 */
export function HeroStudio({ baseDomain, directoryEnabled, cover, intro, note }: Props) {
  const t = useTranslations('landing');
  const navigate = useNavigate();
  const input = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const [listed, setListed] = useState(true);
  const [brand, setBrand] = useState<Brand>('leaf');
  const [tried, setTried] = useState(false);
  const [finding, setFinding] = useState(false);
  const { slug, status, canSubmit, retry } = useSlugAvailability(name);
  const host = `${slug || t('findPlaceholder')}.${baseDomain}`;
  const statusText = t(SLUG_STATUS_KEY[status], { suggestion: `${slug}-quito` });
  const shown = name.trim() || t('previewFallbackName');
  const blocked = tried && !canSubmit;

  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!canSubmit) { setTried(true); input.current?.focus(); return; }
    const q = new URLSearchParams({ name: name.trim(), slug });
    if (directoryEnabled && listed) q.set('listed', '1');
    navigate.push(`/register?${q.toString()}`);
  };

  return (
    <div className="grid items-center gap-10 lg:grid-cols-12 lg:gap-12">
      <div className="grid max-w-xl gap-8 lg:col-span-5">
        {intro}
        {/* El alta vive en una tarjeta blanca: sobre el verde del hero, los campos y el estado de la dirección conservan su contraste. */}
        <form onSubmit={submit} noValidate className="grid gap-5 rounded-2xl bg-bg-surface p-6 text-fg-default shadow-xl ring-1 ring-black/5 sm:p-8">
          <label htmlFor="landing-name" className="text-sm font-medium text-fg-primary">{t('formName')}</label>
          <Input id="landing-name" ref={input} value={name} onChange={(e) => { setName(e.target.value); setTried(false); }} placeholder={t('formNamePlaceholder')}
            autoComplete="organization" maxLength={200} aria-describedby="slug-status" aria-invalid={blocked} className="h-control-lg rounded-lg border-border-default text-base" />
          <div id="slug-status" aria-live="polite" className="flex min-h-10 items-start gap-4 text-sm">
            <span aria-hidden className={cn('mt-3 size-4 shrink-0 rounded-full', DOT[status])} />
            <span className="grid min-w-0 gap-1">
              <span className="break-all font-mono text-fg-primary">{host}</span>
              <span className={blocked ? 'font-medium text-status-danger-fg' : TEXT[status]}>{statusText}</span>
            </span>
            {status === 'error' ? (
              <button type="button" onClick={retry} className="ml-auto min-h-control-sm shrink-0 rounded-md bg-fill-subtle px-5 text-xs font-medium text-fg-primary hover:bg-fill-subtle-hover focus-visible:focus-ring">{t('retry')}</button>
            ) : null}
          </div>
          {/* Campus mínimo para móvil: reacciona al nombre y al color como el completo. */}
          <div data-brand={brand} className="flex items-center gap-5 rounded-xl bg-accent-soft p-5 transition-colors duration-250 lg:hidden">
            <span aria-hidden className="grid size-avatar-lg shrink-0 place-items-center rounded-md bg-accent text-sm font-semibold text-fg-on-brand transition-colors duration-250">{initials(shown)}</span>
            <span className="grid min-w-0 flex-1 gap-1">
              <span className="truncate text-sm font-semibold text-fg-primary">{shown}</span>
              <span id="brand-color-label-compact" className="text-xs text-fg-muted">{t('brandColor')}</span>
            </span>
            <div role="radiogroup" aria-labelledby="brand-color-label-compact" className="flex">
              {BRANDS.map((b) => (
                <button key={b.id} type="button" role="radio" aria-checked={brand === b.id} aria-label={t(b.label)} data-brand={b.id} onClick={() => setBrand(b.id)}
                  className="grid size-control place-items-center rounded-full focus-visible:focus-ring">
                  <span className={cn('size-icon-lg rounded-full bg-accent', brand === b.id ? 'ring-2 ring-accent ring-offset-2 ring-offset-accent-soft' : 'ring-1 ring-inset ring-black/10')} />
                </button>
              ))}
            </div>
          </div>
          {directoryEnabled ? <Switch id="landing-listed" checked={listed} onCheckedChange={setListed} label={t('listedLabel')} /> : null}
          <div className="flex flex-wrap items-center gap-x-6 gap-y-3 pt-2">
            <Button type="submit" size="lg">{t('submit')}</Button>
            <button type="button" aria-expanded={finding} aria-controls="hero-finder" onClick={() => setFinding((v) => !v)}
              className="inline-flex min-h-control-lg items-center rounded-sm text-sm font-medium text-fg-link underline-offset-4 hover:text-fg-link-hover hover:underline focus-visible:focus-ring">{t('haveClassroom')}</button>
          </div>
          {finding ? <div id="hero-finder" className="rounded-xl bg-bg-sunken p-5"><InstitutionFinder baseDomain={baseDomain} idPrefix="hero-find" /></div> : null}
          <p className="text-sm text-fg-muted">{note}</p>
        </form>
      </div>

      <CampusPreview name={name} host={host} brand={brand} onBrandChange={setBrand} cover={cover}
        className="animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both delay-100 duration-500 ease-out-strong lg:col-span-7" />
    </div>
  );
}
