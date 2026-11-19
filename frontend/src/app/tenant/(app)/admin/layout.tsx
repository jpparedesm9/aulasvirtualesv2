import type { ReactNode } from 'react';
import { ZoneMessages } from '@/components/app/zone-messages';

/** Zona de mensajes (ADR-0128): las traducciones de la administración solo viajan al navegador al entrar aquí. */
export default function AdminLayout({ children }: { children: ReactNode }) {
  return <ZoneMessages zone="admin">{children}</ZoneMessages>;
}
