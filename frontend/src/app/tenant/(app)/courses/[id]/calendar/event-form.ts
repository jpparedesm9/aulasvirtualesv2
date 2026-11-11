import { z } from 'zod';
import type { EventInput, EventView, LocationKind } from '@/lib/calendar/types';
import { isoToZonedLocal, zonedLocalToIso } from '@/lib/calendar/zoned';
import { isValidZone } from '@/lib/i18n/timezone';

// Borrador del diálogo de evento y su validación, espejo de `EventRules` del backend (lo que no pasa aquí daría 422).

export const DURATIONS: readonly number[] = [30, 45, 60, 90, 120, 180, 240, 480, 1440];
export const TITLE_MAX = 200;
export const ADDRESS_MAX = 300;
export const DESCRIPTION_MAX = 5000;
const URL_MAX = 512;
/** `https://` en minúsculas, con host y sin espacios (el backend exige además que `URI.create` lo acepte). */
const HTTPS_URL = /^https:\/\/[^\s/]+\S*$/;

export interface EventDraft {
  title: string;
  /** Hora de pared en `timezone` («2026-11-03T10:00»), el valor del `<input type="datetime-local">`. */
  local: string;
  durationMinutes: number;
  timezone: string;
  locationKind: LocationKind;
  locationUrl: string;
  locationAddress: string;
  description: string;
  /** «Para»: todo el ámbito del evento (el curso o la institución), una cohorte o un paralelo. */
  audience: 'ALL' | 'COHORT' | 'GROUP';
  /** La cohorte elegida con `audience: 'COHORT'`; `''` = sin elegir. */
  cohortId: string;
  /** El paralelo elegido con `audience: 'GROUP'`; `''` = sin elegir. */
  groupId: string;
  /** Con `locationKind: 'ONLINE'`: enlace externo (`locationUrl`) o reunión en la plataforma (sin enlace). */
  meeting: 'EXTERNAL' | 'PLATFORM';
  /** Unidad del curso a la que pertenece la clase; `''` = sin unidad. Solo cuenta en los eventos de un curso. */
  sectionId: string;
}

/** Error por campo: clave relativa a `calendar` («form.titleRequired», «errors.EVENT_TIMEZONE_INVALID»). */
export type DraftErrors = Partial<Record<keyof EventDraft, string>>;

const schema = z.object({
  title: z.string().trim().min(1, 'form.titleRequired').max(TITLE_MAX, 'form.titleTooLong').refine((v) => !/[\r\n]/.test(v), 'form.titleNewline'),
  local: z.string().min(1, 'form.whenRequired').regex(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/, 'form.whenInvalid'),
  durationMinutes: z.number(),
  timezone: z.string().refine(isValidZone, 'errors.EVENT_TIMEZONE_INVALID'),
  locationKind: z.enum(['ONLINE', 'IN_PERSON']),
  locationUrl: z.string(),
  locationAddress: z.string(),
  description: z.string().max(DESCRIPTION_MAX, 'form.descriptionTooLong'),
  audience: z.enum(['ALL', 'COHORT', 'GROUP']),
  cohortId: z.string(),
  groupId: z.string(),
  meeting: z.enum(['EXTERNAL', 'PLATFORM']),
  sectionId: z.string(),
});

/** Borrador inicial: el del evento (hora de pared en SU zona) o uno vacío en la zona del usuario, con la unidad `initialSection` si la hay. */
export function draftFrom(event: EventView | undefined, defaultTimezone: string, initialSection = ''): EventDraft {
  if (!event) return { title: '', local: '', durationMinutes: 60, timezone: defaultTimezone, locationKind: 'ONLINE', locationUrl: '', locationAddress: '', description: '', audience: 'ALL', cohortId: '', groupId: '', meeting: 'EXTERNAL', sectionId: initialSection };
  return {
    title: event.title, local: isoToZonedLocal(event.startsAt, event.timezone), durationMinutes: event.durationMinutes, timezone: event.timezone,
    locationKind: event.locationKind, locationUrl: event.meeting ? '' : event.locationUrl ?? '', locationAddress: event.locationAddress ?? '', description: event.description,
    audience: event.cohort ? 'COHORT' : event.group ? 'GROUP' : 'ALL', cohortId: event.cohort?.id ?? '', groupId: event.group?.id ?? '', meeting: event.meeting ? 'PLATFORM' : 'EXTERNAL', sectionId: event.section?.id ?? '',
  };
}

/**
 * Valida el borrador y calcula `startsAt` (la hora de pared en la zona elegida, en UTC). `durations`: las admitidas (las fijas más, al editar,
 * la que ya tuviera el evento). Devuelve el primer error de cada campo; sin errores, la entrada lista para la API. `inCourse`: el evento es de
 * un curso, y solo entonces viaja la unidad (`sectionId: null` = sin unidad).
 */
export function validateDraft(d: EventDraft, durations: readonly number[] = DURATIONS, inCourse = false): { errors: DraftErrors; input: EventInput | null } {
  const errors: DraftErrors = {};
  const parsed = schema.safeParse(d);
  if (!parsed.success) {
    for (const issue of parsed.error.issues) {
      const field = issue.path[0] as keyof EventDraft;
      errors[field] ??= issue.message;
    }
  }
  if (!durations.includes(d.durationMinutes)) errors.durationMinutes ??= 'errors.EVENT_INVALID_WINDOW';
  if (d.audience === 'COHORT' && !d.cohortId) errors.cohortId = 'form.cohortRequired';
  if (d.audience === 'GROUP' && !d.groupId) errors.groupId = 'form.groupRequired';
  const url = d.locationUrl.trim();
  const address = d.locationAddress.trim();
  const platform = d.locationKind === 'ONLINE' && d.meeting === 'PLATFORM';
  if (d.locationKind === 'ONLINE') {
    // La reunión en la plataforma no lleva enlace (el servidor pone el suyo): el enlace solo se exige con «Enlace externo».
    if (!platform && !url) errors.locationUrl = 'form.locationUrlRequired';
    else if (!platform && (url.length > URL_MAX || !HTTPS_URL.test(url))) errors.locationUrl = 'form.locationUrlInvalid';
  } else if (!address) errors.locationAddress = 'form.locationAddressRequired';
  else if (address.length > ADDRESS_MAX) errors.locationAddress = 'form.locationAddressTooLong';
  const startsAt = errors.local || errors.timezone ? null : zonedLocalToIso(d.local, d.timezone);
  if (!startsAt) errors.local ??= 'form.whenInvalid';
  if (Object.keys(errors).length > 0 || !startsAt) return { errors, input: null };
  return {
    errors,
    input: {
      title: d.title.trim(), description: d.description.trim(), startsAt, durationMinutes: d.durationMinutes, timezone: d.timezone, locationKind: d.locationKind,
      // Siempre los dos campos: la audiencia que viaja sustituye a la entera y una cohorte y un paralelo a la vez dan 422.
      audience: { cohortId: d.audience === 'COHORT' ? d.cohortId : null, groupId: d.audience === 'GROUP' ? d.groupId : null },
      ...(inCourse ? { section: { sectionId: d.sectionId || null } } : {}),
      ...(platform ? { meetingProvider: 'REALTIMEKIT' as const } : d.locationKind === 'ONLINE' ? { locationUrl: url } : { locationAddress: address }),
    },
  };
}

/** Solo lo que cambia respecto del evento (`startsAt` se compara por instante: la misma hora escrita en otra zona no es un cambio de hora). */
export function changedFields(event: EventView, input: EventInput): Partial<EventInput> {
  const out: Partial<EventInput> = {};
  if (input.title !== event.title) out.title = input.title;
  if (input.description !== event.description) out.description = input.description;
  if (Date.parse(input.startsAt) !== Date.parse(event.startsAt)) out.startsAt = input.startsAt;
  if (input.durationMinutes !== event.durationMinutes) out.durationMinutes = input.durationMinutes;
  if (input.timezone !== event.timezone) out.timezone = input.timezone;
  const kindChanged = input.locationKind !== event.locationKind;
  if (kindChanged) out.locationKind = input.locationKind;
  // El proveedor viaja solo si cambia: `''` únicamente al quitárselo a un evento que lo tenía (en uno que nunca lo tuvo, el servidor lo
  // tomaría por un cambio de lugar). Al quitarlo, el enlace o la dirección normales viajan siempre (el servidor los exige).
  const platform = input.meetingProvider === 'REALTIMEKIT';
  const dropsProvider = !!event.meeting && !platform;
  if (platform && !event.meeting) out.meetingProvider = 'REALTIMEKIT';
  else if (dropsProvider) out.meetingProvider = '';
  if (input.locationKind === 'ONLINE' && !platform && (kindChanged || dropsProvider || input.locationUrl !== event.locationUrl)) out.locationUrl = input.locationUrl;
  if (input.locationKind === 'IN_PERSON' && (kindChanged || dropsProvider || input.locationAddress !== event.locationAddress)) out.locationAddress = input.locationAddress;
  // La audiencia solo viaja si cambió (ausente = sin cambio) y entonces con los dos campos: la enviada sustituye a la entera.
  const cohortId = input.audience?.cohortId ?? null;
  const groupId = input.audience?.groupId ?? null;
  if (cohortId !== (event.cohort?.id ?? null) || groupId !== (event.group?.id ?? null)) out.audience = { cohortId, groupId };
  // La unidad, igual: solo si cambió (`sectionId: null` la quita).
  if (input.section && input.section.sectionId !== (event.section?.id ?? null)) out.section = input.section;
  if (input.coverAssetId) out.coverAssetId = input.coverAssetId;
  return out;
}
