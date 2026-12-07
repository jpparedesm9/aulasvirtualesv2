import { z } from 'zod';
import type { EventInput, EventView, LocationKind } from '@/lib/calendar/types';
import { isoToZonedLocal, zonedLocalToIso } from '@/lib/calendar/zoned';
import { isValidZone } from '@/lib/i18n/timezone';

// Draft of the event dialog and its validation, a mirror of the backend's `EventRules` (what does not pass here would be a 422).

export const DURATIONS: readonly number[] = [30, 45, 60, 90, 120, 180, 240, 480, 1440];
export const TITLE_MAX = 200;
export const ADDRESS_MAX = 300;
export const DESCRIPTION_MAX = 5000;
const URL_MAX = 512;
/** Lowercase `https://` with a host and no spaces (the backend also requires that `URI.create` accepts it). */
const HTTPS_URL = /^https:\/\/[^\s/]+\S*$/;

export interface EventDraft {
  title: string;
  /** Wall-clock time in `timezone` («2026-11-03T10:00»), the value of the `<input type="datetime-local">`. */
  local: string;
  durationMinutes: number;
  timezone: string;
  locationKind: LocationKind;
  locationUrl: string;
  locationAddress: string;
  description: string;
  /** «Para» (audience): the whole scope of the event (the course or the institution), one cohort or one group. */
  audience: 'ALL' | 'COHORT' | 'GROUP';
  /** The cohort chosen with `audience: 'COHORT'`; `''` = none chosen. */
  cohortId: string;
  /** The group chosen with `audience: 'GROUP'`; `''` = none chosen. */
  groupId: string;
  /** With `locationKind: 'ONLINE'`: external link (`locationUrl`) or in-platform meeting (no link). */
  meeting: 'EXTERNAL' | 'PLATFORM';
  /** Course unit the class belongs to; `''` = no unit. It only matters in a course's events. */
  sectionId: string;
}

/** Error per field: key relative to `calendar` («form.titleRequired», «errors.EVENT_TIMEZONE_INVALID»). */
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

/** Initial draft: the event's (wall-clock time in ITS zone) or an empty one in the user's zone, with the unit `initialSection` if any. */
export function draftFrom(event: EventView | undefined, defaultTimezone: string, initialSection = ''): EventDraft {
  if (!event) return { title: '', local: '', durationMinutes: 60, timezone: defaultTimezone, locationKind: 'ONLINE', locationUrl: '', locationAddress: '', description: '', audience: 'ALL', cohortId: '', groupId: '', meeting: 'EXTERNAL', sectionId: initialSection };
  return {
    title: event.title, local: isoToZonedLocal(event.startsAt, event.timezone), durationMinutes: event.durationMinutes, timezone: event.timezone,
    locationKind: event.locationKind, locationUrl: event.meeting ? '' : event.locationUrl ?? '', locationAddress: event.locationAddress ?? '', description: event.description,
    audience: event.cohort ? 'COHORT' : event.group ? 'GROUP' : 'ALL', cohortId: event.cohort?.id ?? '', groupId: event.group?.id ?? '', meeting: event.meeting ? 'PLATFORM' : 'EXTERNAL', sectionId: event.section?.id ?? '',
  };
}

/**
 * Validates the draft and computes `startsAt` (the wall-clock time in the chosen zone, in UTC). `durations`: the allowed ones (the fixed ones plus,
 * when editing, the one the event already had). Returns the first error of each field; with no errors, the input ready for the API. `inCourse`: the
 * event belongs to a course, and only then does the unit travel (`sectionId: null` = no unit).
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
    // The in-platform meeting carries no link (the server sets its own): the link is only required with «Enlace externo».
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
      // Always both fields: the audience that travels replaces the whole one, and a cohort and a group at once give 422.
      audience: { cohortId: d.audience === 'COHORT' ? d.cohortId : null, groupId: d.audience === 'GROUP' ? d.groupId : null },
      ...(inCourse ? { section: { sectionId: d.sectionId || null } } : {}),
      ...(platform ? { meetingProvider: 'PLATFORM' as const } : d.locationKind === 'ONLINE' ? { locationUrl: url } : { locationAddress: address }),
    },
  };
}

/** Only what changes with respect to the event (`startsAt` is compared as an instant: the same time written in another zone is not a time change). */
export function changedFields(event: EventView, input: EventInput): Partial<EventInput> {
  const out: Partial<EventInput> = {};
  if (input.title !== event.title) out.title = input.title;
  if (input.description !== event.description) out.description = input.description;
  if (Date.parse(input.startsAt) !== Date.parse(event.startsAt)) out.startsAt = input.startsAt;
  if (input.durationMinutes !== event.durationMinutes) out.durationMinutes = input.durationMinutes;
  if (input.timezone !== event.timezone) out.timezone = input.timezone;
  const kindChanged = input.locationKind !== event.locationKind;
  if (kindChanged) out.locationKind = input.locationKind;
  // The provider travels only when it changes: `''` only when removing it from an event that had one (on one that never had it, the server
  // would take it for a place change). When removing it, the normal link or address always travels (the server requires them).
  // An event that already has a meeting keeps its own (RealtimeKit or Nexora): `'PLATFORM'` is only sent when adding it.
  const platform = !!input.meetingProvider;
  const dropsProvider = !!event.meeting && !platform;
  if (platform && !event.meeting) out.meetingProvider = input.meetingProvider;
  else if (dropsProvider) out.meetingProvider = '';
  if (input.locationKind === 'ONLINE' && !platform && (kindChanged || dropsProvider || input.locationUrl !== event.locationUrl)) out.locationUrl = input.locationUrl;
  if (input.locationKind === 'IN_PERSON' && (kindChanged || dropsProvider || input.locationAddress !== event.locationAddress)) out.locationAddress = input.locationAddress;
  // The audience only travels if it changed (absent = no change) and then with both fields: the one sent replaces the whole one.
  const cohortId = input.audience?.cohortId ?? null;
  const groupId = input.audience?.groupId ?? null;
  if (cohortId !== (event.cohort?.id ?? null) || groupId !== (event.group?.id ?? null)) out.audience = { cohortId, groupId };
  // The unit likewise: only if it changed (`sectionId: null` removes it).
  if (input.section && input.section.sectionId !== (event.section?.id ?? null)) out.section = input.section;
  if (input.coverAssetId) out.coverAssetId = input.coverAssetId;
  return out;
}
