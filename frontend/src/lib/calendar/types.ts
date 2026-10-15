export type LocationKind = 'ONLINE' | 'IN_PERSON';

/** Evento del calendario tal como lo entrega el backend (`courseId`/`courseName` nulos = evento de la institución). */
export interface EventView {
  id: string;
  courseId: string | null;
  courseName: string | null;
  title: string;
  description: string;
  startsAt: string;
  endsAt: string;
  durationMinutes: number;
  timezone: string;
  locationKind: LocationKind;
  locationUrl: string | null;
  locationAddress: string | null;
  coverUrl: string | null;
  createdBy: { id: string; name: string };
  canEdit: boolean;
  sequence: number;
}

/** Fecha límite de una tarea o actividad, de solo lectura en el calendario. */
export interface Deadline {
  kind: 'ASSIGNMENT' | 'ACTIVITY';
  courseId: string;
  itemId: string;
  title: string;
  at: string;
  href: string;
}

export interface CalendarPage {
  events: EventView[];
  deadlines: Deadline[];
}

export interface EventInput {
  title: string;
  description: string;
  startsAt: string;
  durationMinutes: number;
  timezone: string;
  locationKind: LocationKind;
  locationUrl?: string;
  locationAddress?: string;
  coverAssetId?: string;
}
