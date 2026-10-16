export type LocationKind = 'ONLINE' | 'IN_PERSON';
export type Freq = 'DAILY' | 'WEEKLY' | 'MONTHLY';
export type Weekday = 'MO' | 'TU' | 'WE' | 'TH' | 'FR' | 'SA' | 'SU';
/** Alcance de editar o borrar un evento de una serie: solo esta ocurrencia o toda la serie (desde ella hacia adelante). */
export type EditScope = 'THIS' | 'ALL';

/** Regla de repetición que se envía al crear o regenerar una serie (`until` es 'yyyy-mm-dd'; exactamente uno de `until`/`count`). */
export interface RecurrenceInput {
  freq: Freq;
  interval: number;
  weekdays?: Weekday[];
  until?: string;
  count?: number;
}

/** Serie a la que pertenece una ocurrencia, tal como la entrega el backend (`weekdays` en orden de lunes a domingo). */
export interface EventSeries {
  id: string;
  freq: Freq;
  interval: number;
  weekdays: Weekday[];
  until: string | null;
  count: number | null;
  /** 'yyyy-mm-dd': día local del ancla de la regla, desde el que cuentan sus huecos (y `count`). */
  startDate: string;
}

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
  series: EventSeries | null;
  /** La ocurrencia se editó por separado y la serie ya no la mueve. */
  detached: boolean;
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
  recurrence?: RecurrenceInput;
}
