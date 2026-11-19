import type { ReactNode } from 'react';
import { ZoneMessages } from '@/components/app/zone-messages';

/** Zona de mensajes (ADR-0128): las traducciones del curso (aula, comunidad, cuestionarios, notas) solo viajan al navegador al entrar aquí. */
export default function CourseLayout({ children }: { children: ReactNode }) {
  return <ZoneMessages zone="course">{children}</ZoneMessages>;
}
