'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Button, Input, Switch } from '@/components/ui';
import { apiFetch } from '@/lib/api/client';
import type { Photo } from '@/lib/landing/media';
import { initials, slugify, SLUG_RE } from '@/lib/landing/slug';
import { useNavigate } from '@/lib/nav/use-navigate';
import { cn } from '@/lib/utils/cn';

type Status = 'idle' | 'short' | 'checking' | 'available' | 'taken' | 'error';
type Check = { slug: string; state: 'available' | 'taken' | 'unknown' };

const STATUS_KEY = { idle: 'statusIdle', short: 'statusShort', checking: 'statusChecking', available: 'statusAvailable', taken: 'statusTaken', error: 'statusError' } as const;
const DOT: Record<Status, string> = { idle: 'bg-neutral-300', short: 'bg-neutral-400', checking: 'bg-citrus-400', available: 'bg-status-success', taken: 'bg-status-danger', error: 'bg-status-warning' };
const TEXT: Record<Status, string> = { idle: 'text-fg-muted', short: 'text-fg-muted', checking: 'text-fg-muted', available: 'text-status-success-fg', taken: 'text-status-danger-fg', error: 'text-status-warning-fg' };
const BRANDS = [
  { id: 'iris', label: 'colorIris' },
  { id: 'leaf', label: 'colorGreen' },
  { id: 'coral', label: 'colorCoral' },
  { id: 'sky', label: 'colorBlue' },
] as const;
type Brand = (typeof BRANDS)[number]['id'];

/**
 * Hero: titular y formulario de alta (nombre → dirección con disponibilidad real) junto a un retrato con un campus en miniatura
 * que se arma con lo escrito y con el color de marca elegido. Al enviar, lleva al asistente de registro con los datos cargados.
 * El interruptor del directorio solo aparece si el backend expone el directorio (`directoryEnabled`).
 */
export function HeroStudio({ baseDomain, directoryEnabled, image, intro }: { baseDomain: string; directoryEnabled: boolean; image: Photo | null; intro: ReactNode }) {
  const t = useTranslations('landing');
  const navigate = useNavigate();
  const input = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const [listed, setListed] = useState(true);
  const [brand, setBrand] = useState<Brand>('iris');
  const [check, setCheck] = useState<Check | null>(null);
  const [nonce, setNonce] = useState(0);

  const slug = slugify(name);
  const slugValid = SLUG_RE.test(slug);
  const host = `${slug || t('findPlaceholder')}.${baseDomain}`;

  // Disponibilidad con debounce de 400 ms: un resultado solo vale para el `slug` que lo originó. `nonce` fuerza el reintento.
  useEffect(() => {
    if (!slugValid) return;
    const ctl = new AbortController();
    const timer = setTimeout(() => {
      apiFetch<{ available: boolean }>(`public/slugs/${encodeURIComponent(slug)}/availability`, { retry: false, signal: ctl.signal })
        .then((r) => setCheck({ slug, state: r.available ? 'available' : 'taken' }))
        .catch(() => { if (!ctl.signal.aborted) setCheck({ slug, state: 'unknown' }); });
    }, 400);
    return () => { clearTimeout(timer); ctl.abort(); };
  }, [slug, slugValid, nonce]);

  const current = check?.slug === slug ? check : null;
  const status: Status = !slug ? 'idle' : !slugValid ? 'short' : !current ? 'checking' : current.state === 'unknown' ? 'error' : current.state;
  const statusText = t(STATUS_KEY[status], { suggestion: `${slug}-quito` });

  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!slugValid || status === 'taken' || status === 'checking') { input.current?.focus(); return; }
    const q = new URLSearchParams({ name: name.trim(), slug });
    if (directoryEnabled && listed) q.set('listed', '1');
    navigate.push(`/register?${q.toString()}`);
  };

  const courses = [
    { title: t('miniCourse1'), label: t('miniPublished'), tone: 'bg-status-success-soft text-status-success-fg' },
    { title: t('miniCourse2'), label: t('miniScheduled'), tone: 'bg-status-info-soft text-status-info-fg' },
    { title: t('miniCourse3'), label: t('miniDraft'), tone: 'bg-fill-subtle text-fg-muted' },
  ];

  return (
    <div className="grid items-center gap-11 lg:grid-cols-2 lg:gap-12">
      <div className="grid max-w-xl gap-7">
        {intro}
        <form onSubmit={submit} noValidate className="grid gap-5 rounded-xl bg-bg-surface p-7 shadow-md ring-1 ring-inset ring-border-subtle">
          <label htmlFor="landing-name" className="text-sm font-medium text-fg-primary">{t('formName')}</label>
          <Input id="landing-name" ref={input} value={name} onChange={(e) => setName(e.target.value)} placeholder={t('formNamePlaceholder')}
            autoComplete="organization" maxLength={200} aria-describedby="slug-status" />
          <div id="slug-status" aria-live="polite" className="flex min-h-10 items-start gap-5 text-sm">
            <span aria-hidden className={cn('mt-3 size-4 shrink-0 rounded-full', DOT[status])} />
            <span className="grid min-w-0 gap-1">
              <span className="break-all font-mono text-fg-primary">{host}</span>
              <span className={TEXT[status]}>{statusText}</span>
            </span>
            {status === 'error' ? (
              <button type="button" onClick={() => setNonce((n) => n + 1)} className="ml-auto h-control-sm shrink-0 rounded-md bg-fill-subtle px-5 text-xs font-medium text-fg-primary hover:bg-fill-subtle-hover focus-visible:focus-ring">{t('retry')}</button>
            ) : null}
          </div>
          {directoryEnabled ? <Switch id="landing-listed" checked={listed} onCheckedChange={setListed} label={t('listedLabel')} /> : null}
          <div className="flex flex-wrap items-center gap-x-6 gap-y-5">
            <Button type="submit" size="lg" className="active:scale-[0.97]">{t('submit')}</Button>
            <a href="#entrar" className="rounded-sm text-sm font-medium text-fg-link underline-offset-4 hover:text-fg-link-hover hover:underline focus-visible:focus-ring">{t('haveClassroom')}</a>
          </div>
        </form>
        <p className="text-sm text-fg-subtle">{t('heroNote')}</p>
      </div>

      <div className="relative mx-auto w-full max-w-xl lg:ml-auto lg:mr-0">
        <div className="aspect-[4/5] overflow-hidden rounded-2xl bg-fill-subtle">
          {image ? <img src={image.src} alt={t('heroImageAlt')} width={image.width} height={image.height} fetchPriority="high" className="size-full object-cover object-[50%_25%]" /> : null}
        </div>
        <div data-brand={brand} role="group" aria-label={t('previewLabel')} className="absolute inset-x-5 bottom-5 overflow-hidden rounded-xl bg-bg-surface shadow-xl sm:inset-x-7 sm:bottom-7">
          <div className="flex items-center gap-5 bg-accent px-6 py-5 text-fg-on-brand transition-colors duration-200">
            <span aria-hidden className="grid size-avatar-lg shrink-0 place-items-center rounded-md bg-white text-sm font-semibold text-accent transition-colors duration-200">{initials(name || t('previewFallbackName'))}</span>
            <div className="grid min-w-0 gap-1">
              <span className="truncate text-sm font-semibold">{name.trim() || t('previewFallbackName')}</span>
              <span className="truncate font-mono text-2xs opacity-90">{host}</span>
            </div>
          </div>
          <div className="grid gap-5 p-6">
            <ul className="grid gap-5">
              {courses.map((c) => (
                <li key={c.title} className="flex items-center gap-5">
                  <span aria-hidden className="h-8 w-10 shrink-0 rounded-md bg-accent-soft ring-1 ring-inset ring-accent/20 transition-colors duration-200" />
                  <span className="min-w-0 flex-1 truncate text-sm text-fg-primary">{c.title}</span>
                  <span className={cn('shrink-0 rounded-full px-5 py-1 text-2xs font-medium', c.tone)}>{c.label}</span>
                </li>
              ))}
            </ul>
            <div className="flex items-center gap-5 border-t border-border-subtle pt-5">
              <span className="text-xs text-fg-muted">{t('brandColor')}</span>
              <div role="radiogroup" aria-label={t('brandColor')} className="ml-auto flex">
                {BRANDS.map((b) => (
                  <button key={b.id} type="button" role="radio" aria-checked={brand === b.id} aria-label={t(b.label)} data-brand={b.id} onClick={() => setBrand(b.id)}
                    className="grid size-control place-items-center rounded-full focus-visible:focus-ring">
                    <span className={cn('size-icon-lg rounded-full bg-accent transition-shadow duration-150',
                      brand === b.id ? 'ring-2 ring-accent ring-offset-2 ring-offset-bg-surface' : 'ring-1 ring-inset ring-black/10')} />
                  </button>
                ))}
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
