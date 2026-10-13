import { getTranslations } from 'next-intl/server';
import { Link } from '@/components/ui';

/** Pantalla 403 compartida por tenant y plataforma (el proxy reescribe /forbidden al segmento del host). */
export async function ForbiddenView() {
  const t = await getTranslations('errors');
  const tc = await getTranslations('common');
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-6 p-9 text-center">
      <h1 className="text-xl font-semibold text-fg-primary">{t('forbiddenTitle')}</h1>
      <p className="text-fg-muted">{t('forbiddenBody')}</p>
      <Link variant="button" buttonVariant="secondary" href="/">{tc('goHome')}</Link>
    </main>
  );
}
