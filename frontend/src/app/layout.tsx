import type { ReactNode } from 'react';
import { getLocale, getMessages, getTimeZone } from 'next-intl/server';
import '@/styles/tailwind.css';
import { fontClassNames } from '@/lib/fonts';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { themeAttributes, type ThemeHtmlAttributes } from '@/lib/theme/css';
import { Providers } from '@/components/app/providers';
import type { ResolvedTheme } from '@/lib/tenant/types';

export const dynamic = 'force-dynamic';

const DEFAULT_ATTRS: ThemeHtmlAttributes = { 'data-theme': 'light', 'data-density': 'comfortable', 'data-nav': 'sidebar' };

async function resolveTheme(): Promise<{ theme: ResolvedTheme | null; title: string }> {
  const { host, kind } = await tenantRequest();
  if (kind === 'platform') return { theme: null, title: 'Aulas Virtuales' };
  try {
    const tenant = await getTenant(host);
    if (!tenant) return { theme: null, title: 'Aulas Virtuales' };
    const theme = await getTheme(host);
    return { theme, title: tenant.name };
  } catch (err) {
    // Backend caído o 5xx: se renderiza con las variables por defecto de tailwind.css.
    console.error('[layout] theme unavailable', err);
    return { theme: null, title: 'Aulas Virtuales' };
  }
}

export default async function RootLayout({ children }: { children: ReactNode }) {
  const { theme, title } = await resolveTheme();
  const attrs = theme ? themeAttributes(theme.tokens) : DEFAULT_ATTRS;
  const locale = await getLocale();
  const messages = await getMessages();
  const timeZone = await getTimeZone();
  const { nonce } = await tenantRequest();
  return (
    <html lang={locale} className={fontClassNames} {...attrs}>
      <head>
        {/* react-style-singleton (scroll-lock de Radix en menús y diálogos) inyecta un <style> en tiempo de ejecución y toma su nonce de __webpack_nonce__; sin él la CSP lo bloquea. */}
        {nonce ? <script nonce={nonce} dangerouslySetInnerHTML={{ __html: `window.__webpack_nonce__=${JSON.stringify(nonce)};` }} /> : null}
        <title>{title}</title>
        <link rel="icon" href={theme?.faviconUrl ?? '/brand/logo-mark.svg'} type={theme?.faviconUrl ? undefined : 'image/svg+xml'} />
        {/* Hoja externa del mismo origen (sin nonce): sobrevive a `router.refresh()`, que trae un nonce distinto al de la CSP del documento. */}
        {theme ? <link rel="stylesheet" href={`/theme.css?v=${theme.version}`} /> : null}
      </head>
      <body className="min-h-dvh bg-bg-app text-fg-default"><Providers locale={locale} messages={messages} timeZone={timeZone}>{children}</Providers></body>
    </html>
  );
}
