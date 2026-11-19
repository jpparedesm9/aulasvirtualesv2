import type { ReactNode } from 'react';
import { headers } from 'next/headers';
import { TenantFrame } from '@/components/app/tenant-frame';
import { ZoneMessages } from '@/components/app/zone-messages';

export default async function AppLayout({ children }: { children: ReactNode }) {
  const path = (await headers()).get('x-pathname') ?? '/';
  return <ZoneMessages zone="app"><TenantFrame path={path}>{children}</TenantFrame></ZoneMessages>;
}
