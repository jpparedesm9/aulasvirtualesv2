'use client';
import { useRouter } from 'next/navigation';
import { useEffect } from 'react';

const LOCALE_SYNCED = 'av_locale_synced';

/**
 * Idioma del usuario cuando aún no hay cookie `av_locale`: se publica una vez por usuario y pestaña y se refresca la página.
 * `cookies().set` no es posible en un layout, por eso la cookie se siembra desde el cliente.
 */
export function useLocaleSeed(initialLocale: string | undefined, userId: string) {
  const router = useRouter();
  useEffect(() => {
    if (!initialLocale) return;
    try { if (sessionStorage.getItem(LOCALE_SYNCED) === userId) return; } catch { /* storage bloqueado: se reintenta en la siguiente carga */ }
    void fetch('/bff/locale', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ locale: initialLocale }), credentials: 'same-origin' })
      .then((r) => {
        if (!r.ok) return;
        try { sessionStorage.setItem(LOCALE_SYNCED, userId); } catch { /* idem */ }
        router.refresh();
      })
      .catch(() => undefined);
  }, [initialLocale, userId, router]);
}
