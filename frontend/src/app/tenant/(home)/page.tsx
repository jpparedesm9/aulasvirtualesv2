import { redirect } from 'next/navigation';
import { PublicHome } from '@/components/site/public-home';
import { getSession } from '@/lib/auth/server';
import { getMaintenance } from '@/lib/site/maintenance';
import { tenantRequest } from '@/lib/tenant/request';
import { Dashboard } from './dashboard';
import { SignedInHome } from './signed-in-home';

/**
 * Sin sesión de usuario: portada pública. Con sesión: el panel de siempre y, si la institución lo pide, la portada encima.
 * Con el mantenimiento activo, el visitante va a /maintenance; el usuario con sesión lo decide el marco (requireSession) según su capacidad.
 * La portada es un componente hijo (async) para que su carga corra en paralelo con la del panel y con /me del marco.
 */
export default async function HomePage() {
  const session = await getSession();
  if (session?.kind !== 'USER') {
    // En mantenimiento la puerta de entrada es la pantalla; /login, /forgot-password y /reset-password no pasan por aquí.
    const { host } = await tenantRequest();
    if ((await getMaintenance(host)).active) redirect('/maintenance');
    return <PublicHome />;
  }
  return (
    <div className="flex flex-col gap-7">
      <SignedInHome />
      <Dashboard />
    </div>
  );
}
