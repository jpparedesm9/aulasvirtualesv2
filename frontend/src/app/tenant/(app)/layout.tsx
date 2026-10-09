import type { ReactNode } from 'react';
import { headers } from 'next/headers';
import { TenantFrame } from '@/components/app/tenant-frame';

export default async function AppLayout({ children }: { children: ReactNode }) {
  const path = (await headers()).get('x-pathname') ?? '/';
  return <TenantFrame path={path}>{children}</TenantFrame>;
}
