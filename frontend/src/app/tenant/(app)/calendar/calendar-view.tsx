'use client';
import { CalendarTab } from '../courses/[id]/calendar/calendar-tab';

/**
 * Calendario general: los eventos de todos mis cursos y los de la institución, con el curso en cada tarjeta.
 * «Nuevo evento» (solo con `event:manage`) crea un evento de la institución (`courseId: null`).
 */
export function CalendarView({ canManage, canEditProfile = false, timezone }: { canManage: boolean; canEditProfile?: boolean; timezone: string }) {
  return <CalendarTab canEdit={canManage} canEditProfile={canEditProfile} timezone={timezone} showCourseName />;
}
