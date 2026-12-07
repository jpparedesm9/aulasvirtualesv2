import type { GroupRef } from '@/lib/api/types';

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

export type AttendanceStatus = 'GOING' | 'NOT_GOING';

/** Totales de asistencia, la respuesta propia y si quien mira puede responder ahora (es de la audiencia y el evento no terminó). */
export interface AttendanceSummary {
  going: number;
  notGoing: number;
  mine: AttendanceStatus | null;
  canRespond: boolean;
}

export interface Attendee {
  id: string;
  name: string;
}

/** Lista para quien edita el evento: quién asistirá, quién no y cuántos de la audiencia no respondieron. */
export interface Attendees {
  going: Attendee[];
  notGoing: Attendee[];
  noResponse: number;
}

/** Cohorte de la institución a la que se puede limitar un evento. */
export interface CohortOption {
  id: string;
  name: string;
}

/** Reunión en la plataforma de un evento: la ventana de entrada ([opensAt, closesAt]) y si hay alguien dentro ahora. */
export interface MeetingView {
  /** Service that hosts the room: decides the recording notice and the room `/meet/<id>` opens. */
  provider: 'REALTIMEKIT' | 'NEXORA';
  live: boolean;
  /** informativo: la UI recalcula con opensAt/closesAt/now */
  joinable: boolean;
  opensAt: string;
  closesAt: string;
}

/** Credencial para entrar a la reunión (`POST tenant/events/{id}/meeting/join`). */
export interface MeetingJoin {
  token: string;
  role: 'HOST' | 'PARTICIPANT';
  expiresAt: string;
  title: string;
  /** Quedan minutos de grabación en el cupo del mes (ADR-0101); si no, la sala avisa al anfitrión antes de grabar. */
  recordingAllowed: boolean;
  /** Room service: `REALTIMEKIT` opens the Cloudflare kit; `NEXORA`, the `<nexora-meeting>` element served from `serverUrl`. */
  provider: 'REALTIMEKIT' | 'NEXORA';
  /** Nexora base URL (`https://…`); only with `NEXORA`, `null` with RealtimeKit. */
  serverUrl: string | null;
}

/** Estado de una grabación de la reunión: las tres primeras son transitorias (el servidor sigue trabajando); `READY` y `FAILED` son terminales. */
export type RecordingStatus = 'RECORDING' | 'UPLOADING' | 'IMPORTING' | 'READY' | 'FAILED';

/** Grabación de la reunión de un evento (`GET tenant/events/{id}/recordings`, en orden cronológico). `error` es un código corto (`rtk-errored` = grabación vacía). */
export interface RecordingView {
  id: string;
  status: RecordingStatus;
  error: string | null;
  startedAt: string | null;
  stoppedAt: string | null;
  durationSeconds: number | null;
  sizeBytes: number | null;
  /** Ítem del curso donde se publicó; nulo = aún no publicada. */
  publishedItemId: string | null;
}

/** Enlace firmado y temporal para reproducir una grabación (nunca se registra ni se guarda en la caché de consultas). */
export interface RecordingPlayback {
  url: string;
  expiresAt: string;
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
  /** Puede editarlo ahora: baja a `false` en un curso de solo lectura (periodo cerrado). Decide solo escrituras. */
  canEdit: boolean;
  /** Tiene el permiso de editarlo sin mirar el periodo: decide las lecturas de quien edita (asistentes, grabaciones), nunca una escritura. */
  canViewAsEditor: boolean;
  sequence: number;
  series: EventSeries | null;
  /** La ocurrencia se editó por separado y la serie ya no la mueve. */
  detached: boolean;
  attendance: AttendanceSummary;
  /** Cohorte a la que se limita el evento; nula = todo el curso (o toda la institución). */
  cohort: CohortOption | null;
  /** Paralelo al que se limita el evento (un curso con paralelos); nulo = sin paralelo. Excluyente con la cohorte. */
  group: GroupRef | null;
  /** Reunión en la plataforma (el enlace del evento es entonces `/meet/<id>`); nula = enlace externo o presencial. */
  meeting: MeetingView | null;
  /** Unidad del curso a la que pertenece el evento; nula = sin unidad. */
  section: { id: string; title: string; position: number } | null;
}

/** Fecha límite de una tarea, de una actividad del foro o el cierre de un cuestionario, de solo lectura en el calendario. */
export interface Deadline {
  kind: 'ASSIGNMENT' | 'ACTIVITY' | 'QUIZ' | 'SCORM';
  courseId: string;
  itemId: string;
  title: string;
  at: string;
  href: string;
}

/** Estado del enlace de suscripción del usuario; nunca incluye el enlace (solo se entrega al crearlo). */
export interface FeedStatus {
  active: boolean;
  createdAt: string | null;
  lastUsedAt: string | null;
}

/** Enlace recién creado o rotado: es la única vez que el backend lo entrega. */
export interface FeedCreated {
  url: string;
  webcalUrl: string;
  createdAt: string;
}

export interface CalendarPage {
  events: EventView[];
  deadlines: Deadline[];
  /** La institución tiene activas las reuniones en la plataforma (se ofrecen al crear o editar un evento en línea). */
  meetingsEnabled: boolean;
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
  /** `'PLATFORM'` = in-platform meeting (no `locationUrl`): the server resolves it to the institution's current provider. `'REALTIMEKIT'` is also accepted. In a PATCH, `''` removes it (and requires a normal link or address). */
  meetingProvider?: 'REALTIMEKIT' | 'PLATFORM' | '';
  coverAssetId?: string;
  recurrence?: RecurrenceInput;
  /** Ausente en un PATCH = sin cambio; si viaja, sustituye la audiencia entera, así que lleva siempre los dos campos (como mucho uno no nulo; `null` y `null` = todo el curso). */
  audience?: { cohortId: string | null; groupId: string | null };
  /** Ausente en un PATCH = sin cambio; `sectionId: null` quita la unidad. */
  section?: { sectionId: string | null };
}
