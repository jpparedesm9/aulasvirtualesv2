import type { ReactNode } from 'react';
import { ZoneMessages } from '@/components/app/zone-messages';

/** Zona de mensajes (ADR-0128): las traducciones de la compra de la membresía solo viajan al navegador al entrar aquí. */
export default function JoinLayout({ children }: { children: ReactNode }) {
  return <ZoneMessages zone="join">{children}</ZoneMessages>;
}
