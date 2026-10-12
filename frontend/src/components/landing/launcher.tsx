'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useState, type FormEvent } from 'react';
import { Button, Field, FormMessage, Input, Switch } from '@/components/ui';
import { apiFetch } from '@/lib/api/client';
import { initials, slugify, SLUG_RE } from '@/lib/landing/slug';
import { useNavigate } from '@/lib/nav/use-navigate';

type Check = { slug: string; state: 'available' | 'taken' | 'unknown' };

/**
 * Lanzador del hero: nombre de la institución → dirección en vivo (con disponibilidad real) → asistente de registro con los datos ya cargados.
 * El interruptor del directorio solo aparece si el backend expone el directorio (`directoryEnabled`).
 */
export function Launcher({ baseDomain, directoryEnabled }: { baseDomain: string; directoryEnabled: boolean }) {
  const t = useTranslations('landing');
  const navigate = useNavigate();
  const [name, setName] = useState('');
  const [listed, setListed] = useState(true);
  const [touched, setTouched] = useState(false);
  const [check, setCheck] = useState<Check | null>(null);

  const slug = slugify(name);
  const slugValid = SLUG_RE.test(slug);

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

  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      <Field htmlFor="landing-name" label={t('launcherName')} error={nameError}>
        <Input id="landing-name" value={name} onChange={(e) => setName(e.target.value)} onBlur={() => setTouched(true)}
          placeholder={t('launcherNamePlaceholder')} autoComplete="organization" maxLength={200} />
      </Field>

      <div className="grid gap-4">
        <span className="text-sm font-medium text-fg-primary">{t('launcherAddress')}</span>
        <div className="break-all rounded-md border border-dashed border-border-strong px-6 py-5 font-mono text-sm text-fg-default">
          <span className="font-medium text-accent">{slugValid ? slug : t('launcherSlugFallback')}</span>
          <span className="text-fg-muted">.{baseDomain}</span>
        </div>
        <div aria-live="polite" className="min-h-5">
          {status === 'checking' ? <FormMessage>{t('launcherChecking')}</FormMessage> : null}
          {status === 'available' ? <FormMessage tone="success">{t('launcherAvailable')}</FormMessage> : null}
          {status === 'taken' ? <FormMessage tone="error">{t('launcherTaken')}</FormMessage> : null}
        </div>
      </div>

      {directoryEnabled ? (
        <div className="grid gap-5 rounded-lg bg-bg-sunken p-6">
          <Switch id="landing-listed" checked={listed} onCheckedChange={setListed} label={t('launcherListed')} />
          <p className="text-sm text-fg-muted">{t('launcherListedHelp')}</p>
          {listed ? (
            <div className="flex items-center gap-5 rounded-md bg-bg-surface p-5 ring-1 ring-inset ring-border-subtle" aria-label={t('launcherPreview')}>
              <span aria-hidden className="grid size-avatar-xl place-items-center rounded-lg bg-accent-soft font-display text-lg font-semibold text-accent">
                {initials(name)}
              </span>
              <div className="min-w-0">
                <p className="truncate text-sm font-semibold text-fg-primary">{name.trim() || t('launcherPreviewFallback')}</p>
                <p className="truncate font-mono text-xs text-fg-muted">{slugValid ? slug : t('launcherSlugFallback')}.{baseDomain}</p>
              </div>
            </div>
          ) : null}
        </div>
      ) : null}

      <Button type="submit" size="lg" className="w-full active:scale-[0.98]">{t('launcherSubmit')}</Button>
    </form>
  );
}
