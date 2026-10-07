import type { ReactNode } from 'react';
import { cookies } from 'next/headers';
import '@/styles/tailwind.css';
import { fontClassNames } from '@/lib/fonts';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { themeAttributes, type ThemeHtmlAttributes } from '@/lib/theme/css';
import { ThemeStyle } from '@/components/theme/ThemeStyle';
import type { ResolvedTheme } from '@/lib/tenant/types';

export const dynamic = 'force-dynamic';

const LOCALES = ['es', 'en'];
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
  const { nonce } = await tenantRequest();
  const { theme, title } = await resolveTheme();
  const attrs = theme ? themeAttributes(theme.tokens) : DEFAULT_ATTRS;
  const rawLocale = (await cookies()).get('av_locale')?.value;
  const locale = rawLocale && LOCALES.includes(rawLocale) ? rawLocale : 'es';
  return (
    <html lang={locale} className={fontClassNames} {...attrs}>
      <head>
        <title>{title}</title>
        <link rel="icon" href={theme?.faviconUrl ?? '/brand/logo-mark.svg'} type={theme?.faviconUrl ? undefined : 'image/svg+xml'} />
        {theme ? <ThemeStyle theme={theme} nonce={nonce} /> : null}
      </head>
      <body className="min-h-dvh bg-bg-app text-fg-default">{children}</body>
    </html>
  );
}
