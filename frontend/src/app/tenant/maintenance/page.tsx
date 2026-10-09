import type { Metadata } from 'next';
import { getTranslations } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import { Brand } from '@/components/app/brand';
import { MaintenanceScreen } from '@/components/site/maintenance-screen';
import { MaintenanceSignOut } from '@/components/site/maintenance-sign-out';
import { Link } from '@/components/ui';
import { getMe, getSession, hasCapability } from '@/lib/auth/server';
import { getMaintenance } from '@/lib/site/maintenance';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';

export async function generateMetadata(): Promise<Metadata> {
  return { robots: { index: false, follow: false } };
}

/** Un administrador con bypass que llega aquí (marcador, vuelta atrás) no ve la pantalla: puede entrar. Un fallo de /me no debe convertir el mantenimiento en una página de error. */
async function canBypass(session: { kind: 'USER' | 'PLATFORM' } | null): Promise<boolean> {
  if (session?.kind !== 'USER') return false;
  try {
    const me = await getMe();
    return me ? hasCapability(me, 'tenant:maintenance:bypass') : false;
  } catch (err) {
    console.error('[site] could not read the session on the maintenance screen', err instanceof Error ? err.message : 'unknown error');
    return false;
  }
}

/**
 * Con sesión de usuario pero el access vencido, `getSession()` da null y se ve «Ingresar» en vez de «Cerrar sesión»: es aceptable (al ingresar se renueva la sesión).
 * Pantalla pública de mantenimiento (ruta propia: un layout no puede sustituir a la página y ambos se renderizan en paralelo).
 * Sin mantenimiento activo, o con bypass, vuelve a `/`. Sin `loading.tsx` (decisión 0029).
 */
export default async function MaintenancePage() {
  const { host } = await tenantRequest();
  const [state, session, tenant, theme, td, tc] = await Promise.all([
    getMaintenance(host), getSession(), getTenant(host), getTheme(host), getTranslations('site.maintenance'), getTranslations('common'),
  ]);
  if (!tenant) notFound();
  if (!state.active) redirect('/');
  if (await canBypass(session)) redirect('/');
  return (
    <div className="min-h-dvh bg-bg-app">
      <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-6 focus:top-6 focus:z-50 focus:rounded-md focus:bg-bg-surface focus:px-6 focus:py-4 focus:text-sm focus:focus-ring">{tc('skipToContent')}</a>
      <header className="flex items-center justify-between gap-4 border-b border-border-subtle px-6 py-4">
        <Brand name={tenant.name} logoUrl={theme.logoUrl} />
        {session?.kind === 'USER' ? <MaintenanceSignOut /> : <Link href="/login" className="text-sm">{td('signIn')}</Link>}
      </header>
      <main id="main" className="mx-auto w-full max-w-6xl px-6 py-9">
        <MaintenanceScreen title={state.title} message={state.message} endsAt={state.endsAt} />
      </main>
    </div>
  );
}
