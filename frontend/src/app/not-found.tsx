import { getTranslations } from 'next-intl/server';

export default async function NotFound() {
  const t = await getTranslations('errors');
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
      <img src="/brand/logo-mark.svg" alt="" width={40} height={40} />
      <h1 className="text-xl font-semibold text-fg-primary">{t('notFoundTitle')}</h1>
      <p className="text-fg-muted">{t('notFoundBody')}</p>
    </main>
  );
}
