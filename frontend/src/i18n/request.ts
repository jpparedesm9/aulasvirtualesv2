import { cookies, headers } from 'next/headers';
import { getRequestConfig } from 'next-intl/server';
import { COOKIE } from '@/lib/auth/cookies';
import { resolveLocale, SUPPORTED_LOCALES } from '@/lib/i18n/locale';
import { getTenant } from '@/lib/tenant/server';

export default getRequestConfig(async () => {
  const store = await cookies();
  const h = await headers();
  const kind = h.get('x-tenant-kind');
  const host = h.get('x-tenant-host') ?? '';
  let tenantDefault: string | null = null;
  let supported: readonly string[] = SUPPORTED_LOCALES;
  if (kind === 'tenant' && host) {
    const tenant = await getTenant(host).catch(() => null);
    if (tenant) { tenantDefault = tenant.defaultLocale; supported = tenant.supportedLocales; }
  }
  const locale = resolveLocale({ cookie: store.get(COOKIE.locale)?.value, userLocale: null, tenantDefault, supported });
  // Zona explícita: next-intl usaría la del proceso del servidor y la del navegador en el cliente, y el HTML renderizado en uno y otro
  // no coincidiría (desajuste de hidratación en las fechas). Es la misma que fija `NextIntlClientProvider` en components/app/providers.tsx.
  return { locale, timeZone: 'UTC', messages: (await import(`../../messages/${locale}.json`)).default };
});
