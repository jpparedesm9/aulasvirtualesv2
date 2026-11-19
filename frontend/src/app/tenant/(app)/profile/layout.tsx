import type { ReactNode } from 'react';
import { ZoneMessages } from '@/components/app/zone-messages';

/** Zona de mensajes (ADR-0128): las traducciones del perfil solo viajan al navegador al entrar aquí. */
export default function ProfileLayout({ children }: { children: ReactNode }) {
  return <ZoneMessages zone="profile">{children}</ZoneMessages>;
}
