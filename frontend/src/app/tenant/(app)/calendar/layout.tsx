import type { ReactNode } from 'react';
import { ZoneMessages } from '@/components/app/zone-messages';

/** Zona de mensajes (ADR-0128): las traducciones del calendario solo viajan al navegador al entrar aquí. */
export default function CalendarLayout({ children }: { children: ReactNode }) {
  return <ZoneMessages zone="calendar">{children}</ZoneMessages>;
}
