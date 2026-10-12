'use client';
import { BookOpen, Lock } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { Button, Field, FormMessage, Input, Switch } from '@/components/ui';
import { apiFetch } from '@/lib/api/client';
import type { Photo } from '@/lib/landing/media';
import { initials, slugify, SLUG_RE } from '@/lib/landing/slug';
import { useNavigate } from '@/lib/nav/use-navigate';
import { cn } from '@/lib/utils/cn';

const BRANDS = ['iris', 'sky', 'leaf', 'coral'] as const;
type Brand = (typeof BRANDS)[number];
const BAR = ['w-2/3', 'w-1/3', 'w-1/2'] as const;
type Check = { slug: string; state: 'available' | 'taken' | 'unknown' };

/**
 * Hero interactivo: a la izquierda el titular y el formulario de alta; a la derecha, un campus en miniatura que se arma con lo que se
 * escribe (dirección real, nombre) y con el color de marca elegido. Al enviar, lleva al asistente de registro con los datos cargados.
 * El interruptor del directorio solo aparece si el backend expone el directorio (`directoryEnabled`).
 */
export function HeroStudio({ baseDomain, directoryEnabled, intro, image }: { baseDomain: string; directoryEnabled: boolean; intro: ReactNode; image: Photo | null }) {
  const t = useTranslations('landing');
  const navigate = useNavigate();
  const [name, setName] = useState('');
  const [listed, setListed] = useState(true);
  const [brand, setBrand] = useState<Brand>('iris');
  const [touched, setTouched] = useState(false);
  const [check, setCheck] = useState<Check | null>(null);

  const slug = slugify(name);
  const slugValid = SLUG_RE.test(slug);
  const address = `${slugValid ? slug : t('launcherSlugFallback')}.${baseDomain}`;

  // Disponibilidad con debounce de 400 ms: un resultado solo vale para el `slug` que lo originó.
  useEffect(() => {
    if (!slugValid) return;
    const ctl = new AbortController();
    const timer = setTimeout(() => {
      apiFetch<{ available: boolean }>(`public/slugs/${encodeURIComponent(slug)}/availability`, { retry: false, signal: ctl.signal })
        .then((r) => setCheck({ slug, state: r.available ? 'available' : 'taken' }))
        .catch(() => { if (!ctl.signal.aborted) setCheck({ slug, state: 'unknown' }); });
    }, 400);
    return () => { clearTimeout(timer); ctl.abort(); };
  }, [slug, slugValid]);

  const current = check?.slug === slug ? check : null;
  const status = !slugValid ? null : !current ? 'checking' : current.state;
  const nameError = touched && !slugValid ? t('launcherNameRequired') : undefined;

  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    setTouched(true);
    if (!slugValid || status === 'taken') return;
    const q = new URLSearchParams({ name: name.trim(), slug });
    if (directoryEnabled && listed) q.set('listed', '1');
    navigate.push(`/register?${q.toString()}`);
  };

  const courses = [t('previewCourse1'), t('previewCourse2'), t('previewCourse3')];

  return (
    <div className="grid items-start gap-11 lg:grid-cols-[minmax(0,5fr)_minmax(0,6fr)] lg:gap-12">
      <div id="crear" className="grid scroll-mt-9 gap-9 lg:sticky lg:top-10">
        {intro}
        <form onSubmit={submit} noValidate className="grid gap-7">
          <Field htmlFor="landing-name" label={t('launcherName')} error={nameError}>
            <Input id="landing-name" value={name} onChange={(e) => setName(e.target.value)} onBlur={() => setTouched(true)}
              placeholder={t('launcherNamePlaceholder')} autoComplete="organization" maxLength={200} />
          </Field>
          <div aria-live="polite" className="-mt-4 min-h-5">
            {status === 'checking' ? <FormMessage>{t('launcherChecking')}</FormMessage> : null}
            {status === 'available' ? <FormMessage tone="success">{t('launcherAvailable', { address })}</FormMessage> : null}
            {status === 'taken' ? <FormMessage tone="error">{t('launcherTaken')}</FormMessage> : null}
          </div>
          {directoryEnabled ? (
            <div className="grid gap-3">
              <Switch id="landing-listed" checked={listed} onCheckedChange={setListed} label={t('launcherListed')} />
              <p className="text-sm text-fg-muted">{t('launcherListedHelp')}</p>
            </div>
          ) : null}
          <div className="flex flex-col gap-5 sm:flex-row sm:items-center">
            <Button type="submit" size="lg" className="active:scale-[0.97]">{t('launcherSubmit')}</Button>
            <a href="#entrar" className="rounded-sm text-sm font-medium text-fg-link underline-offset-4 hover:text-fg-link-hover hover:underline focus-visible:focus-ring">{t('heroHaveClassroom')}</a>
          </div>
        </form>
      </div>

      <div className="grid gap-7">
        {image ? (
          <img src={image.src} alt={image.alt} width={image.width} height={image.height} fetchPriority="high"
            className="aspect-[4/5] w-full rounded-2xl object-cover object-[50%_25%] sm:aspect-[5/4] lg:aspect-square" />
        ) : null}
        <div data-brand={brand} role="img" aria-label={t('previewLabel')}
          className={cn('relative overflow-hidden rounded-2xl bg-bg-surface shadow-xl ring-1 ring-border-default', image && 'lg:-mt-24 lg:ml-[-3rem]')}>
          <div className="flex items-center gap-5 border-b border-border-subtle bg-bg-sunken px-6 py-5">
            <Lock aria-hidden className="size-icon shrink-0 text-fg-muted" />
            <p className="min-w-0 flex-1 truncate rounded-full bg-bg-surface px-6 py-3 font-mono text-xs text-fg-default ring-1 ring-inset ring-border-subtle">{address}</p>
          </div>
          <div className="grid gap-9 p-7 sm:p-9">
            <div className="flex items-center gap-6">
              <span aria-hidden className="grid size-avatar-xl shrink-0 place-items-center rounded-lg bg-accent font-display text-lg font-semibold text-fg-on-brand transition-colors duration-200">{initials(name)}</span>
              <div className="min-w-0">
                <p className="truncate font-display text-xl font-semibold tracking-tight text-fg-primary">{name.trim() || t('launcherPreviewFallback')}</p>
                <p className="text-sm text-fg-muted">{t('previewWelcome')}</p>
              </div>
            </div>
            <div className="grid gap-5">
              <p className="text-sm font-semibold text-fg-primary">{t('previewMyCourses')}</p>
              <ul className="grid gap-5 sm:grid-cols-3">
                {courses.map((c, i) => (
                  <li key={c} className="grid gap-5 rounded-lg border border-border-subtle p-5">
                    <span aria-hidden className="grid h-avatar-xl place-items-center rounded-md bg-accent-soft text-accent transition-colors duration-200"><BookOpen className="size-icon-lg" /></span>
                    <p className="text-sm font-semibold leading-snug text-fg-primary">{c}</p>
                    <span aria-hidden className="block h-1 rounded-full bg-fill-subtle"><span className={cn('block h-full rounded-full bg-accent transition-colors duration-200', BAR[i % BAR.length])} /></span>
                  </li>
                ))}
              </ul>
            </div>
          </div>
        </div>

        <div className="grid gap-4">
          <div className="flex flex-wrap items-center gap-5">
            <span className="text-sm font-medium text-fg-primary">{t('brandLabel')}</span>
            <div className="flex gap-4" role="group" aria-label={t('brandLabel')}>
              {BRANDS.map((b) => (
                <button key={b} type="button" data-brand={b} aria-pressed={brand === b} aria-label={t(`brand_${b}`)} onClick={() => setBrand(b)}
                  className={cn('grid size-control place-items-center rounded-full transition-transform duration-150 ease-out focus-visible:focus-ring active:scale-[0.9]',
                    brand === b ? 'ring-2 ring-fg-primary ring-offset-2 ring-offset-bg-app' : 'hover:scale-110')}>
                  <span className="size-icon-lg rounded-full bg-accent" />
                </button>
              ))}
            </div>
          </div>
          <p className="text-sm text-fg-muted">{t('previewCaption')}</p>
        </div>
      </div>
    </div>
  );
}
