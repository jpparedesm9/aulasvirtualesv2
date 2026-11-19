import type { ReactNode } from 'react';
import { ZoneMessages } from '@/components/app/zone-messages';

/** Zona de mensajes (ADR-0128): las traducciones de la verificación de certificados solo viajan al navegador al entrar aquí. */
export default function VerifyLayout({ children }: { children: ReactNode }) {
  return <ZoneMessages zone="verify">{children}</ZoneMessages>;
}
