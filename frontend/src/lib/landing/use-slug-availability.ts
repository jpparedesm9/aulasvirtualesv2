'use client';
import { useEffect, useState } from 'react';
import { apiFetch } from '@/lib/api/client';
import { slugify, SLUG_RE } from './slug';

export type SlugStatus = 'idle' | 'short' | 'checking' | 'available' | 'taken' | 'error';
type Check = { slug: string; state: 'available' | 'taken' | 'unknown' };

/** Clave de traducción (`landing`) del mensaje de cada estado. */
export const SLUG_STATUS_KEY = {
  idle: 'statusIdle', short: 'statusShort', checking: 'statusChecking', available: 'statusAvailable', taken: 'statusTaken', error: 'statusError',
} as const;

/**
 * Nombre → dirección con disponibilidad real (`public/slugs/{slug}/availability`), compartido por el lanzador del hero y el del cierre.
 * Debounce de 400 ms; un resultado solo vale para el `slug` que lo originó. `retry` fuerza una nueva consulta tras un error.
 */
export function useSlugAvailability(name: string) {
  const [check, setCheck] = useState<Check | null>(null);
  const [nonce, setNonce] = useState(0);
  const slug = slugify(name);
  const slugValid = SLUG_RE.test(slug);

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
  const status: SlugStatus = !slug ? 'idle' : !slugValid ? 'short' : !current ? 'checking' : current.state === 'unknown' ? 'error' : current.state;
  /** Se puede enviar: dirección válida y no ocupada ni pendiente de comprobar. */
  const canSubmit = slugValid && status !== 'taken' && status !== 'checking';
  return { slug, slugValid, status, canSubmit, retry: () => setNonce((n) => n + 1) };
}
