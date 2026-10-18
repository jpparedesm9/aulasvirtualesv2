import type { ReactNode } from 'react';
import { cookies, headers } from 'next/headers';
import { notFound } from 'next/navigation';
import { MaintenanceBanner } from '@/components/site/maintenance-banner';
import { TenantShell } from '@/components/app/tenant-shell';
import { hasCapability, requireSession } from '@/lib/auth/server';
import { COOKIE } from '@/lib/auth/cookies';
import { isLocale } from '@/lib/i18n/locale';
import { getMaintenance } from '@/lib/site/maintenance';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';

/**
 * Marco autenticado del tenant (sesión, tema, shell, vista previa de /design). Lo usan `(app)/layout.tsx` y `(home)/layout.tsx`
 * (este último solo cuando hay sesión: sin ella `/` es la portada pública).
 */
export async function TenantFrame({ path, children }: { path: string; children: ReactNode }) {
  const { host } = await tenantRequest();
  // Mismos argumentos que la guardia de requireSession: `cache` los une en una sola petición, que corre a la vez que /me.
  const maintenance = getMaintenance(host);
  // Tenant y tema arrancan antes de esperar a /me (en caché regional casi siempre; antes se pedían después). El `catch` vacío evita un
  // rechazo sin manejar si requireSession redirige; el error real se vuelve a lanzar abajo al esperar la promesa original.
  const tenantP = getTenant(host); tenantP.catch(() => undefined);
  const themeP = getTheme(host); themeP.catch(() => undefined);
  const { me } = await requireSession(path);
  const [tenant, theme, state] = await Promise.all([tenantP, themeP, maintenance]);
  if (!tenant) notFound();
  // Vista previa del editor de tema (iframe): solo contenido, sin shell. Únicamente en /design: en cualquier otra ruta `?preview=1` se ignora.
  if ((await headers()).get('x-preview') === '1' && /^\/design(\/|\?|$)/.test(path)) return <>{children}</>;
  // Sin cookie de idioma, el del usuario se aplica desde el cliente (los layouts no pueden escribir cookies).
  const hasLocaleCookie = Boolean((await cookies()).get(COOKIE.locale)?.value);
  const initialLocale = !hasLocaleCookie && isLocale(me.locale) && tenant.supportedLocales.includes(me.locale) ? me.locale : undefined;
  return (
    <TenantShell me={me} brand={{ name: tenant.name, logoUrl: theme.logoUrl }} navStyle={theme.tokens.layout.navStyle} supportedLocales={tenant.supportedLocales} initialLocale={initialLocale}
      banner={state.active && hasCapability(me, 'tenant:maintenance:bypass') ? <MaintenanceBanner href="/admin/maintenance" /> : undefined}>
      {children}
    </TenantShell>
  );
}
