'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Button } from '@/components/ui';
import { apiFetch } from '@/lib/api/client';
import { institutionUrl, parseInstitutionInput } from '@/lib/landing/slug';
import { leavePage } from '@/lib/nav/pending';

type State = 'idle' | 'invalid' | 'checking' | 'found' | 'notfound' | 'error';
const TEXT: Record<State, string> = { idle: 'text-fg-muted', invalid: 'text-status-danger-fg', checking: 'text-fg-muted', found: 'text-status-success-fg', notfound: 'text-status-danger-fg', error: 'text-status-warning-fg' };

/**
 * «¿Ya tienes un aula?»: comprueba con el servidor que la dirección exista (la disponibilidad ocupada significa «existe») y lleva
 * al inicio de sesión. Solo acepta un slug o `slug.dominio`, nunca una URL libre.
 */
export function InstitutionFinder({ baseDomain, idPrefix = 'find' }: { baseDomain: string; idPrefix?: string }) {
  const t = useTranslations('landing');
  const [value, setValue] = useState('');
  const [state, setState] = useState<State>('idle');
  const [host, setHost] = useState('');

  const submit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const slug = parseInstitutionInput(value, baseDomain);
    if (!slug || slug.length < 3) { setState('invalid'); return; }
    setState('checking');
    try {
      const r = await apiFetch<{ available: boolean }>(`public/slugs/${encodeURIComponent(slug)}/availability`, { retry: false });
      if (r.available) { setState('notfound'); return; }
      const url = institutionUrl(slug, baseDomain, window.location);
      setHost(new URL(url).host);
      setState('found');
      leavePage();          // otro host: navegación completa; la nube aparece si el acceso de la institución tarda
      window.location.assign(url);
    } catch {
      setState('error');
    }
  };

  const message = { idle: '', invalid: t('findInvalid'), checking: t('findChecking'), found: t('findFound', { host }), notfound: t('findNotFound'), error: t('findError') }[state];

  return (
    <form onSubmit={submit} noValidate className="grid gap-4">
      <div className="flex flex-wrap gap-4">
        <label className="flex h-control-lg min-w-0 flex-1 basis-64 items-center rounded-lg border border-border-strong bg-bg-surface pl-6 pr-3 font-mono text-sm text-fg-muted focus-within:border-border-focus focus-within:shadow-focus">
          <span className="sr-only">{t('findLabel')}</span>
          <input value={value} onChange={(e) => { setValue(e.target.value); setState('idle'); }} placeholder={t('findPlaceholder')} autoComplete="off" autoCapitalize="none" spellCheck={false}
            aria-describedby={`${idPrefix}-status`} className="h-full min-w-0 flex-1 bg-transparent font-mono text-sm text-fg-primary outline-none placeholder:text-fg-muted" />
          <span className="shrink-0 pr-4">.{baseDomain}</span>
        </label>
        <Button type="submit" size="lg" variant="strong" loading={state === 'checking'}>
          {state === 'checking' ? t('findBusy') : t('findSubmit')}
        </Button>
      </div>
      <p id={`${idPrefix}-status`} aria-live="polite" className={`min-h-5 text-sm ${TEXT[state]}`}>{message}</p>
    </form>
  );
}
