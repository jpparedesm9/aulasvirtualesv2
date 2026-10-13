import { getTranslations } from 'next-intl/server';

export default async function NotFound() {
  const t = await getTranslations('errors');
  const tc = await getTranslations('common');
  return (
    <main className="mx-auto flex min-h-dvh max-w-md flex-col items-center justify-center gap-4 p-8 text-center">
      <img src="/brand/logo-mark.svg" alt="" width={40} height={40} />
      <h1 className="text-xl font-semibold text-fg-primary">{t('notFoundTitle')}</h1>
      <p className="text-fg-muted">{t('notFoundBody')}</p>
      {/* `<a>` y no el `Link` de la UI: este límite raíz entra en el JS inicial de todas las rutas y un 404 no necesita navegación de cliente. */}
      <a href="/" className="text-sm text-fg-link hover:underline focus-visible:focus-ring">{tc('goHome')}</a>
    </main>
  );
}
