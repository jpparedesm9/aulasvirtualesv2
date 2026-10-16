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
  /** «Para»: todo el ámbito del evento (el curso o la institución) o una cohorte. */
  audience: 'ALL' | 'COHORT';
  /** La cohorte elegida con `audience: 'COHORT'`; `''` = sin elegir. */
  cohortId: string;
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
  audience: z.enum(['ALL', 'COHORT']),
  cohortId: z.string(),
});

/** Borrador inicial: el del evento (hora de pared en SU zona) o uno vacío en la zona del usuario. */
export function draftFrom(event: EventView | undefined, defaultTimezone: string): EventDraft {
  if (!event) return { title: '', local: '', durationMinutes: 60, timezone: defaultTimezone, locationKind: 'ONLINE', locationUrl: '', locationAddress: '', description: '', audience: 'ALL', cohortId: '' };
  return {
    title: event.title, local: isoToZonedLocal(event.startsAt, event.timezone), durationMinutes: event.durationMinutes, timezone: event.timezone,
    locationKind: event.locationKind, locationUrl: event.locationUrl ?? '', locationAddress: event.locationAddress ?? '', description: event.description,
    audience: event.cohort ? 'COHORT' : 'ALL', cohortId: event.cohort?.id ?? '',
  };
}

/**
 * Valida el borrador y calcula `startsAt` (la hora de pared en la zona elegida, en UTC). `durations`: las admitidas (las fijas más, al editar,
 * la que ya tuviera el evento). Devuelve el primer error de cada campo; sin errores, la entrada lista para la API.
 */
export function validateDraft(d: EventDraft, durations: readonly number[] = DURATIONS): { errors: DraftErrors; input: EventInput | null } {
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
  const url = d.locationUrl.trim();
  const address = d.locationAddress.trim();
  if (d.locationKind === 'ONLINE') {
    if (!url) errors.locationUrl = 'form.locationUrlRequired';
    else if (url.length > URL_MAX || !HTTPS_URL.test(url)) errors.locationUrl = 'form.locationUrlInvalid';
  } else if (!address) errors.locationAddress = 'form.locationAddressRequired';
  else if (address.length > ADDRESS_MAX) errors.locationAddress = 'form.locationAddressTooLong';
  const startsAt = errors.local || errors.timezone ? null : zonedLocalToIso(d.local, d.timezone);
  if (!startsAt) errors.local ??= 'form.whenInvalid';
  if (Object.keys(errors).length > 0 || !startsAt) return { errors, input: null };
  return {
    errors,
    input: {
      title: d.title.trim(), description: d.description.trim(), startsAt, durationMinutes: d.durationMinutes, timezone: d.timezone, locationKind: d.locationKind,
      audience: { cohortId: d.audience === 'COHORT' ? d.cohortId : null },
      ...(d.locationKind === 'ONLINE' ? { locationUrl: url } : { locationAddress: address }),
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
  if (input.locationKind === 'ONLINE' && (kindChanged || input.locationUrl !== event.locationUrl)) out.locationUrl = input.locationUrl;
  if (input.locationKind === 'IN_PERSON' && (kindChanged || input.locationAddress !== event.locationAddress)) out.locationAddress = input.locationAddress;
  // La audiencia solo viaja si cambió (ausente = sin cambio; `cohortId: null` quita la cohorte).
  const cohortId = input.audience?.cohortId ?? null;
  if (cohortId !== (event.cohort?.id ?? null)) out.audience = { cohortId };
  if (input.coverAssetId) out.coverAssetId = input.coverAssetId;
  return out;
}
