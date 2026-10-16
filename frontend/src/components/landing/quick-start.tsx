'use client';
import { useTranslations } from 'next-intl';
import { useRef, useState, type FormEvent } from 'react';
import { Button } from '@/components/ui';
import { SLUG_STATUS_KEY, useSlugAvailability } from '@/lib/landing/use-slug-availability';
import { useNavigate } from '@/lib/nav/use-navigate';
import { cn } from '@/lib/utils/cn';
import { DOT, TEXT } from './hero-studio';

/**
 * Lanzador del cierre: el mismo contrato que el del hero (nombre → dirección con disponibilidad → `/register`), en una sola línea,
 * para que quien llegó al final de la página pueda empezar sin volver arriba.
 */
export function QuickStart({ baseDomain, directoryEnabled }: { baseDomain: string; directoryEnabled: boolean }) {
  const t = useTranslations('landing');
  const navigate = useNavigate();
  const input = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const { slug, status, canSubmit, retry } = useSlugAvailability(name);
  const host = `${slug || t('findPlaceholder')}.${baseDomain}`;

  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    if (!canSubmit) { input.current?.focus(); return; }
    const q = new URLSearchParams({ name: name.trim(), slug });
    if (directoryEnabled) q.set('listed', '1');
    navigate.push(`/register?${q.toString()}`);
  };

  return (
    <form onSubmit={submit} noValidate className="grid gap-4">
      <div className="flex flex-wrap gap-4">
        <label className="flex h-control-lg min-w-0 flex-1 basis-64 items-center rounded-lg border border-border-strong bg-bg-surface px-6 text-base text-fg-primary focus-within:border-border-focus focus-within:shadow-focus">
          <span className="sr-only">{t('formName')}</span>
          <input ref={input} value={name} onChange={(e) => setName(e.target.value)} placeholder={t('formNamePlaceholder')} autoComplete="organization" maxLength={200}
            aria-describedby="quick-status" className="h-full min-w-0 flex-1 bg-transparent outline-none placeholder:text-fg-subtle" />
        </label>
        <Button type="submit" size="lg" className="active:scale-[0.97]">{t('submit')}</Button>
      </div>
      <div id="quick-status" aria-live="polite" className="flex min-h-10 items-start gap-4 text-sm">
        <span aria-hidden className={cn('mt-3 size-4 shrink-0 rounded-full', DOT[status])} />
        <span className="grid min-w-0 gap-1">
          <span className="break-all font-mono text-fg-primary">{host}</span>
          <span className={TEXT[status]}>{t(SLUG_STATUS_KEY[status], { suggestion: `${slug}-quito` })}</span>
        </span>
        {status === 'error' ? (
          <button type="button" onClick={retry} className="ml-auto h-control-sm shrink-0 rounded-md bg-fill-subtle px-5 text-xs font-medium text-fg-primary hover:bg-fill-subtle-hover focus-visible:focus-ring">{t('retry')}</button>
        ) : null}
      </div>
    </form>
  );
}
