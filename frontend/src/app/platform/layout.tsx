import type { ReactNode } from 'react';
import { ZoneMessages } from '@/components/app/zone-messages';

export default function PlatformLayout({ children }: { children: ReactNode }) {
  return <ZoneMessages zone="platform">{children}</ZoneMessages>;
}
