'use client';
import { CircleAlert, CircleCheck, CircleX, Globe, LoaderCircle } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Button, Input, Switch } from '@/components/ui';
import type { Photo } from '@/lib/landing/media';
import { SLUG_STATUS_KEY, useSlugAvailability, type SlugStatus } from '@/lib/landing/use-slug-availability';
import { useNavigate } from '@/lib/nav/use-navigate';
import { cn } from '@/lib/utils/cn';
import { CampusPreview, type Brand } from './campus-preview';
import { InstitutionFinder } from './institution-finder';
import { CARD_ON_GREEN } from './tokens';

/** Icono y color de texto de cada estado de la dirección: el estado no depende solo del color (icono + texto). */
const STATUS_ICON = {
  idle: { Icon: Globe, tone: 'text-fg-muted' }, short: { Icon: CircleAlert, tone: 'text-fg-muted' }, checking: { Icon: LoaderCircle, tone: 'text-fg-muted' },
  available: { Icon: CircleCheck, tone: 'text-status-success-fg' }, taken: { Icon: CircleX, tone: 'text-status-danger-fg' }, error: { Icon: CircleAlert, tone: 'text-status-warning-fg' },
} as const satisfies Record<SlugStatus, { Icon: typeof Globe; tone: string }>;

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
 * de muestra, que se arma con lo escrito y con el color de marca elegido. Al enviar, lleva al asistente de registro con los datos cargados.
 * El interruptor del directorio solo aparece si el backend expone el directorio (`directoryEnabled`). En móvil primero van el mensaje y el
 * formulario y después la vista previa. La disponibilidad es la consulta real de `use-slug-availability` (nada simulado).
 * Accesibilidad: etiqueta visible y ayuda enlazadas al campo (`aria-describedby`), estado de la dirección con icono y texto en una región
 * `role="status"` y, al intentar enviar con la dirección no válida, un aviso `role="alert"` y el foco vuelve al campo.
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
  const [busy, setBusy] = useState(false);
  const { slug, status, canSubmit, retry } = useSlugAvailability(name);
  const host = `${slug || t('findPlaceholder')}.${baseDomain}`;
  const statusText = t(SLUG_STATUS_KEY[status], { suggestion: `${slug}-quito` });
  const blocked = tried && !canSubmit;
  const { Icon, tone } = STATUS_ICON[status];

  // Si la navegación no ocurre (p. ej. sin red), el botón vuelve a estar disponible en lugar de quedar en «Abriendo…».
  useEffect(() => {
    if (!busy) return;
    const timer = setTimeout(() => setBusy(false), 8000);
    return () => clearTimeout(timer);
  }, [busy]);

  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (busy) return;
    if (!canSubmit) { setTried(true); input.current?.focus(); return; }
    const q = new URLSearchParams({ name: name.trim(), slug });
    if (directoryEnabled && listed) q.set('listed', '1');
    setBusy(true);
    navigate.push(`/register?${q.toString()}`);
  };

  return (
    <div className="grid grid-cols-[minmax(0,1fr)] items-center gap-10 lg:grid-cols-12 lg:gap-12">
      <div className="grid max-w-xl gap-7 lg:col-span-6">
        {intro}
        <form onSubmit={submit} noValidate aria-busy={busy} className={cn(CARD_ON_GREEN, 'grid gap-5 p-6 sm:p-7')}>
          <div className="grid gap-2">
            <label htmlFor="landing-name" className="text-sm font-semibold text-fg-primary">{t('formName')}</label>
            <Input id="landing-name" ref={input} value={name} onChange={(e) => { setName(e.target.value); setTried(false); }} placeholder={t('formNamePlaceholder')}
              autoComplete="organization" maxLength={200} aria-describedby="landing-name-hint landing-address" aria-invalid={blocked} className="h-control-lg rounded-lg border-border-default text-base" />
            <p id="landing-name-hint" className="text-xs text-fg-muted">{t('formHint')}</p>
          </div>

          <div id="landing-address" role="status" aria-live="polite" className="flex min-h-[4.25rem] items-start gap-4 rounded-lg bg-bg-sunken px-5 py-4 text-sm">
            <Icon aria-hidden className={cn('mt-0.5 size-icon-lg shrink-0', tone, status === 'checking' && 'animate-spin motion-reduce:animate-none')} />
            <span className="grid min-w-0 gap-1">
              <span className="text-xs text-fg-muted">{t('formAddress')}</span>
              <span className="break-all font-mono text-fg-primary">https://{host}</span>
              <span className={blocked ? 'font-medium text-status-danger-fg' : tone}>{statusText}</span>
            </span>
            {status === 'error' ? (
              <button type="button" onClick={retry} className="ml-auto min-h-control-sm shrink-0 rounded-md bg-bg-surface px-5 text-xs font-medium text-fg-primary ring-1 ring-inset ring-border-default hover:bg-fill-subtle focus-visible:focus-ring">{t('retry')}</button>
            ) : null}
          </div>
          {blocked ? <p role="alert" className="-mt-2 text-sm font-medium text-status-danger-fg">{t('formBlocked')}</p> : null}

          {directoryEnabled ? <Switch id="landing-listed" checked={listed} onCheckedChange={setListed} label={t('listedLabel')} /> : null}

          <div className="grid gap-3 sm:flex sm:flex-wrap sm:items-center sm:gap-x-6">
            <Button type="submit" size="lg" loading={busy} className="w-full sm:w-auto">{busy ? t('submitBusy') : t('submit')}</Button>
            <button type="button" aria-expanded={finding} aria-controls="hero-finder" onClick={() => setFinding((v) => !v)}
              className="inline-flex min-h-control-lg items-center justify-center rounded-sm text-sm font-medium text-fg-link underline-offset-4 hover:text-fg-link-hover hover:underline focus-visible:focus-ring">{t('haveClassroom')}</button>
          </div>
          {finding ? <div id="hero-finder" className="rounded-xl bg-bg-sunken p-5"><InstitutionFinder baseDomain={baseDomain} idPrefix="hero-find" /></div> : null}
          <p className="text-sm text-fg-muted">{note}</p>
        </form>
      </div>

      <CampusPreview name={name} host={host} brand={brand} onBrandChange={setBrand} cover={cover} className="lg:col-span-6" />
    </div>
  );
}
