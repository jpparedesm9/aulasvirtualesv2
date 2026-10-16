'use client';
import { useTranslations } from 'next-intl';
import { useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Button, Input, Switch } from '@/components/ui';
import type { Photo } from '@/lib/landing/media';
import { SLUG_STATUS_KEY, useSlugAvailability, type SlugStatus } from '@/lib/landing/use-slug-availability';
import { useNavigate } from '@/lib/nav/use-navigate';
import { cn } from '@/lib/utils/cn';
import { CampusPreview, type Brand } from './campus-preview';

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
 */
export function HeroStudio({ baseDomain, directoryEnabled, cover, intro, note }: Props) {
  const t = useTranslations('landing');
  const navigate = useNavigate();
  const input = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const [listed, setListed] = useState(true);
  const [brand, setBrand] = useState<Brand>('iris');
  const { slug, status, canSubmit, retry } = useSlugAvailability(name);
  const host = `${slug || t('findPlaceholder')}.${baseDomain}`;
  const statusText = t(SLUG_STATUS_KEY[status], { suggestion: `${slug}-quito` });

  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!canSubmit) { input.current?.focus(); return; }
    const q = new URLSearchParams({ name: name.trim(), slug });
    if (directoryEnabled && listed) q.set('listed', '1');
    navigate.push(`/register?${q.toString()}`);
  };

  return (
    <div className="grid items-center gap-10 lg:grid-cols-12 lg:gap-12">
      <div className="grid max-w-xl gap-8 lg:col-span-5">
        {intro}
        <form onSubmit={submit} noValidate className="grid gap-5">
          <label htmlFor="landing-name" className="text-sm font-medium text-fg-primary">{t('formName')}</label>
          <Input id="landing-name" ref={input} value={name} onChange={(e) => setName(e.target.value)} placeholder={t('formNamePlaceholder')}
            autoComplete="organization" maxLength={200} aria-describedby="slug-status" className="h-control-lg rounded-lg border-border-default text-base" />
          <div id="slug-status" aria-live="polite" className="flex min-h-10 items-start gap-4 text-sm">
            <span aria-hidden className={cn('mt-3 size-4 shrink-0 rounded-full', DOT[status])} />
            <span className="grid min-w-0 gap-1">
              <span className="break-all font-mono text-fg-primary">{host}</span>
              <span className={TEXT[status]}>{statusText}</span>
            </span>
            {status === 'error' ? (
              <button type="button" onClick={retry} className="ml-auto h-control-sm shrink-0 rounded-md bg-fill-subtle px-5 text-xs font-medium text-fg-primary hover:bg-fill-subtle-hover focus-visible:focus-ring">{t('retry')}</button>
            ) : null}
          </div>
          {directoryEnabled ? <Switch id="landing-listed" checked={listed} onCheckedChange={setListed} label={t('listedLabel')} /> : null}
          <div className="flex flex-wrap items-center gap-x-6 gap-y-5 pt-2">
            <Button type="submit" size="lg" className="active:scale-[0.97]">{t('submit')}</Button>
            <a href="#entrar" className="rounded-sm text-sm font-medium text-fg-link underline-offset-4 hover:text-fg-link-hover hover:underline focus-visible:focus-ring">{t('haveClassroom')}</a>
          </div>
          <p className="text-sm text-fg-subtle">{note}</p>
        </form>
      </div>

      <CampusPreview name={name} host={host} brand={brand} onBrandChange={setBrand} cover={cover}
        className="animate-in fade-in-0 slide-in-from-bottom-6 fill-mode-both delay-150 duration-700 lg:col-span-7" />
    </div>
  );
}
