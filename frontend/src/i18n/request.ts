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
  return { locale, messages: (await import(`../../messages/${locale}.json`)).default };
});
