import type { ReactNode } from 'react';
import { headers } from 'next/headers';
import { TenantFrame } from '@/components/app/tenant-frame';
import { getSession } from '@/lib/auth/server';

/** `/` es la portada pública para quien no tiene sesión de usuario (sin marco ni requireSession) y el panel dentro del marco para quien sí. */
export default async function HomeLayout({ children }: { children: ReactNode }) {
  const session = await getSession();
  if (session?.kind !== 'USER') return <>{children}</>;
  const path = (await headers()).get('x-pathname') ?? '/';
  return <TenantFrame path={path}>{children}</TenantFrame>;
}
