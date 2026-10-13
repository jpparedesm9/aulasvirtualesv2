'use client';
import { useTranslations } from 'next-intl';

export default function GlobalError({ reset }: { error: Error & { digest?: string }; reset: () => void }) {
  const t = useTranslations();
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
      <h1 className="text-xl font-semibold text-fg-primary">{t('errors.generic')}</h1>
      <button type="button" onClick={reset} className="rounded-md bg-accent px-6 py-3 font-medium text-fg-on-brand hover:bg-accent-hover focus-visible:focus-ring">{t('common.retry')}</button>
      {/* Recarga completa a propósito: tras un error de render no se confía en el estado del enrutador del cliente. */}
      <a href="/" className="text-sm text-fg-link hover:underline focus-visible:focus-ring">{t('common.goHome')}</a>
    </main>
  );
}
