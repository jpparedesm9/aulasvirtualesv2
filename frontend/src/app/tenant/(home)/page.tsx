import { PublicHome } from '@/components/site/public-home';
import { getSession } from '@/lib/auth/server';
import { Dashboard } from './dashboard';
import { SignedInHome } from './signed-in-home';

/**
 * Sin sesión de usuario: portada pública. Con sesión: el panel de siempre y, si la institución lo pide, la portada encima.
 * La portada es un componente hijo (async) para que su carga corra en paralelo con la del panel y con /me del marco.
 */
export default async function HomePage() {
  const session = await getSession();
  if (session?.kind !== 'USER') return <PublicHome />;
  return (
    <div className="flex flex-col gap-7">
      <SignedInHome />
      <Dashboard />
    </div>
  );
}
