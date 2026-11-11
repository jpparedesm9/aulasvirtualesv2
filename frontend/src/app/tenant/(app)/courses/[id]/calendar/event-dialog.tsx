'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Button, Dialog, DialogContent, Field, Input, RadioGroup, Select } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { uploadEventCover } from '@/lib/calendar/cover';
import { useCreateEvent, useEligibleCohorts, useUpdateEvent } from '@/lib/calendar/hooks';
import { followStartDate, recurrenceDraftFrom, remainingCount, sameRecurrence, seriesFromHere, validateRecurrence, type RecurrenceDraft } from '@/lib/calendar/recurrence';
import type { EditScope, EventView, LocationKind } from '@/lib/calendar/types';
import { useGroups } from '@/lib/groups/hooks';
import { unitTitle } from '@/lib/material/blocks';
import { useCourseMaterial } from '@/lib/material/hooks';
import { Composer } from '../community/composer';
import { CoverPicker, type CoverPickerHandle, type PickedCover } from './cover-picker';
import { ADDRESS_MAX, DESCRIPTION_MAX, DURATIONS, TITLE_MAX, changedFields, draftFrom, validateDraft, type DraftErrors, type EventDraft } from './event-form';
import { RecurrenceFields } from './recurrence-fields';
import { TimezoneSelect } from './timezone-select';

export interface EventDialogProps {
  /** Curso del evento; `null` = evento de la institución. */
  courseId: string | null;
  /** Sin `event`, crea uno nuevo. */
  event?: EventView;
  /** Zona con la que arranca el formulario (la del usuario). */
  defaultTimezone: string;
  /** La institución tiene activas las reuniones en la plataforma (si no, solo se ofrece el enlace externo; el evento que ya la tiene la conserva). */
  meetingsEnabled: boolean;
  /** Al crear, la unidad preseleccionada (p. ej. «Nueva clase» desde la página de una unidad). */
  initialSection?: string;
  onClose(): void;
  onSaved(e: EventView): void;
}

/** Códigos del backend con mensaje propio en `calendar.errors`; el resto, el genérico. */
const KNOWN_ERRORS = new Set(['EVENT_INVALID_WINDOW', 'EVENT_LOCATION_INVALID', 'EVENT_LOCATION_REQUIRED', 'EVENT_TIMEZONE_INVALID', 'EVENT_COVER_INVALID',
  'EVENT_RECURRENCE_INVALID', 'EVENT_SCOPE_INVALID', 'EVENT_COHORT_INVALID', 'EVENT_GROUP_INVALID', 'MEETINGS_NOT_ENABLED', 'CONFLICT', 'QUOTA_EXCEEDED', 'FORBIDDEN', 'NOT_FOUND', 'COURSE_READ_ONLY']);
const MAX: Partial<Record<keyof EventDraft, number>> = { title: TITLE_MAX, locationAddress: ADDRESS_MAX, description: DESCRIPTION_MAX };
/** Radix no admite un `value` vacío en sus opciones: «Sin unidad» viaja en el `Select` con este valor y en el borrador como `''`. */
const NO_SECTION = 'none';

/**
 * Crear o editar un evento: título, fecha y hora de pared en la zona elegida (se envía en UTC), duración, zona, lugar (enlace https, reunión en la plataforma o
 * dirección), descripción y portada. Al editar solo se envían los campos cambiados. Si la API rechaza, el borrador se conserva.
 */
export function EventDialog({ courseId, event, defaultTimezone, meetingsEnabled, initialSection, onClose, onSaved }: EventDialogProps) {
  const t = useTranslations('calendar');
  const tc = useTranslations('common');
  const tu = useTranslations('units');
  const create = useCreateEvent(courseId);
  const update = useUpdateEvent(event?.id ?? '');
  const [draft, setDraft] = useState<EventDraft>(() => draftFrom(event, defaultTimezone, initialSection));
  // Día del evento tal como se abrió (en su zona): con una serie, cambiarlo regenera las ocurrencias futuras.
  const [eventDay] = useState(() => draftFrom(event, defaultTimezone).local.slice(0, 10));
  const series = event?.series ?? null;
  const [scope, setScope] = useState<EditScope>('THIS');
  const cohortsQuery = useEligibleCohorts(courseId);
  const groupsQuery = useGroups(courseId ?? '', { enabled: !!courseId });
  // Las unidades del curso para «Unidad» (vista de editor: también borradores y programadas). Un evento de la institución no tiene unidad.
  // La unidad del evento que no esté entre las cargadas (o mientras cargan) se añade a las opciones para que siga seleccionada, como la cohorte.
  const sectionOptions = (useCourseMaterial(courseId ?? '', 'editor', !!courseId).data?.sections ?? []).map((s) => ({ value: s.id, label: unitTitle(s, tu).heading }));
  if (event?.section && !sectionOptions.some((o) => o.value === event.section?.id)) sectionOptions.unshift({ value: event.section.id, label: unitTitle(event.section, tu).heading });
  const [rec, setRec] = useState<RecurrenceDraft>(() => recurrenceDraftFrom(series, eventDay));
  const [recSubmitted, setRecSubmitted] = useState(false);
  const [cover, setCover] = useState<PickedCover | null>(null);
  // Mientras se recorta la portada, «Guardar» no envía y Escape cancela el recorte en vez de cerrar el diálogo.
  const picker = useRef<CoverPickerHandle>(null);
  const cropping = useRef(false);
  // La portada ya subida en un intento anterior (el guardado falló después) no se vuelve a subir.
  const uploaded = useRef<{ file: File; assetId: string } | null>(null);
  const [errors, setErrors] = useState<DraftErrors>({});
  const [coverError, setCoverError] = useState<string | undefined>();
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // Quitarle la reunión de la plataforma a un evento que la tiene pide confirmación antes de guardar.
  const [confirmingSwitch, setConfirmingSwitch] = useState(false);
  // `busy` se lee de la clausura (un segundo clic en el mismo render lo vería falso): el cerrojo síncrono evita guardar dos veces.
  const locked = useRef(false);
  const controller = useRef<AbortController | null>(null);
  useEffect(() => () => controller.current?.abort(), []);

  const set = <K extends keyof EventDraft>(key: K, value: EventDraft[K]) => setDraft((d) => ({ ...d, [key]: value }));
  const fieldError = (key: keyof EventDraft) => (errors[key] ? t(errors[key], { max: MAX[key] ?? 0 }) : undefined);
  // La duración que ya tuviera el evento (creada por la API con otro valor) sigue siendo elegible.
  const durations = event && !DURATIONS.includes(event.durationMinutes) ? [...DURATIONS, event.durationMinutes].sort((a, b) => a - b) : DURATIONS;
  const startDay = draft.local.slice(0, 10);
  // La regla cuenta al crear, al convertir un evento suelto en serie y, en una serie, solo con «Todos los eventos».
  const recActive = series ? scope === 'ALL' : rec.kind !== 'NONE';
  const recCheck = recActive ? validateRecurrence(rec, startDay) : { error: null, value: null };
  // La regla de la serie normalizada con el MISMO día de inicio que el borrador (y las veces que quedan desde este evento): si el usuario no
  // tocó la regla, el borrador coincide con ella y no se envía, aunque esta ocurrencia esté desprendida en otro día de la semana.
  const seriesHere = series ? seriesFromHere(series, eventDay, startDay) : null;
  const regenerates = !!series && scope === 'ALL'
    && (startDay !== eventDay || draft.timezone !== event?.timezone || (recCheck.value !== null && !sameRecurrence(recCheck.value, seriesHere)));
  // «Para» solo se ofrece si hay cohortes que elegir (o el evento ya tiene una: sin permiso para listarlas, se ve la suya). Una cohorte del
  // evento que ya no es elegible se añade a las opciones para que siga seleccionada.
  const cohortOptions = [...(cohortsQuery.data ?? [])];
  if (event?.cohort && !cohortOptions.some((c) => c.id === event.cohort?.id)) cohortOptions.unshift(event.cohort);
  // Igual con los paralelos: solo en un evento de curso y si el curso los tiene; el del evento que quien edita ya no ve se añade a las opciones.
  const groupOptions = courseId ? (groupsQuery.data ?? []).map((g) => ({ id: g.id, name: g.name })) : [];
  if (event?.group && !groupOptions.some((g) => g.id === event.group?.id)) groupOptions.unshift(event.group);
  const showCohorts = cohortOptions.length > 0;
  const showGroups = groupOptions.length > 0;
  const showAudience = showCohorts || showGroups;
  // La audiencia de una serie es una sola: con «Solo este evento» no se cambia (el backend lo rechazaría), igual que la repetición.
  const audienceLocked = busy || (!!series && scope === 'THIS');
  const durationLabel = (m: number) => (m < 60 ? t('minutes', { count: m }) : m % 60 ? t('form.hoursMinutes', { hours: Math.floor(m / 60), minutes: m % 60 }) : t('form.hours', { count: m / 60 }));

  const submit = async (e: React.FormEvent | null, switchConfirmed = false) => {
    e?.preventDefault();
    if (locked.current) return;
    if (cropping.current) { setCoverError(t('form.cropPending')); return; }
    const { errors: next, input } = validateDraft(draft, durations, !!courseId);
    setErrors(next);
    setRecSubmitted(true);
    setFormError(null);
    setCoverError(undefined);
    if (!input || recCheck.error) return;
    if (event?.meeting && !input.meetingProvider && !switchConfirmed) { setConfirmingSwitch(true); return; }
    locked.current = true;
    const ac = new AbortController();
    controller.current = ac;
    const { signal } = ac;
    let saved = false;
    setBusy(true);
    try {
      if (cover) {
        try {
          if (uploaded.current?.file !== cover.file) uploaded.current = { file: cover.file, assetId: (await uploadEventCover(cover.file, courseId, signal)).assetId };
          input.coverAssetId = uploaded.current.assetId;
        } catch (err) {
          if (signal.aborted) return;
          // Un rechazo del backend (cuota, tipo) se explica; un fallo de red o del PUT, con el mensaje de la portada.
          if (isApiError(err) && KNOWN_ERRORS.has(err.code)) setFormError(t(`errors.${err.code}`));
          else setCoverError(t('form.coverFailed'));
          return;
        }
      }
      if (signal.aborted) return;
      let view: EventView;
      if (event) {
        const diff = changedFields(event, input);
        // Con «Solo este evento» en una serie la audiencia nunca viaja (422 EVENT_SCOPE_INVALID).
        if (series && scope === 'THIS') delete diff.audience;
        // Solo con «Todos» (o al convertir un evento suelto en serie) viaja la regla, y solo si cambió; con «Solo este evento» nunca.
        if (recCheck.value && !sameRecurrence(recCheck.value, seriesHere)) diff.recurrence = recCheck.value;
        view = Object.keys(diff).length === 0 ? event : await update.mutateAsync({ partial: diff, scope: series ? scope : diff.recurrence ? 'ALL' : 'THIS' });
      } else {
        if (recCheck.value) input.recurrence = recCheck.value;
        view = await create.mutateAsync(input);
      }
      if (signal.aborted) return;
      saved = true;
      onSaved(view);
    } catch (err) {
      // Una portada rechazada no se reenvía: el siguiente intento la sube de nuevo.
      if (isApiError(err) && err.code === 'EVENT_COVER_INVALID') uploaded.current = null;
      if (!signal.aborted) setFormError(t(isApiError(err) && KNOWN_ERRORS.has(err.code) ? `errors.${err.code}` : 'errors.generic'));
    } finally {
      // Tras guardar el formulario sigue bloqueado hasta que quien lo monta lo desmonte; solo un fallo lo libera.
      if (!saved && !signal.aborted) { locked.current = false; setBusy(false); }
    }
  };

  const onWhen = (local: string) => {
    set('local', local);
    if (!local) return;
    const nextDay = local.slice(0, 10);
    // Sin repetición elegida, los valores por defecto (día de inicio, fin a tres meses) siguen a la fecha. Con una regla en juego (al crear o
    // con «Todos»), el día de inicio viejo se sustituye por el nuevo; al crear, un fin por fecha que quede antes del inicio se corre.
    if (!series && rec.kind === 'NONE') setRec(recurrenceDraftFrom(null, nextDay));
    else if (recActive && startDay && nextDay !== startDay) setRec((d) => followStartDate(d, startDay, nextDay, { keepUntil: !!series }));
  };
  /** La regla de la serie con «Todos»: «tras N veces» cuenta desde este evento y el día de inicio es el de la fecha del borrador. */
  const allDraft = (): RecurrenceDraft => {
    const d = recurrenceDraftFrom(series, eventDay);
    const left = series ? remainingCount(series, eventDay) : null;
    return followStartDate(left === null ? d : { ...d, count: left }, eventDay, startDay, { keepUntil: true });
  };
  const changeScope = (next: EditScope) => {
    setScope(next);
    setRecSubmitted(false);
    // Cada alcance parte de la regla de la serie: «Solo este evento» la muestra tal cual y descarta lo que se hubiera tocado.
    setRec(next === 'THIS' ? recurrenceDraftFrom(series, eventDay) : allDraft());
    // La audiencia, igual: «Solo este evento» vuelve a la del evento y descarta lo que se hubiera tocado.
    if (next === 'THIS') setDraft((d) => ({ ...d, audience: event?.cohort ? 'COHORT' : event?.group ? 'GROUP' : 'ALL', cohortId: event?.cohort?.id ?? '', groupId: event?.group?.id ?? '' }));
  };
  const online = draft.locationKind === 'ONLINE';
  // La elección solo existe en línea y con reuniones activas; un evento que ya la tiene la sigue mostrando aunque se hayan desactivado.
  const showMeetingChoice = online && (meetingsEnabled || !!event?.meeting);
  const urlField = (
    <Field htmlFor="event-url" label={t('form.locationUrl')} help={t('form.locationUrlHelp')} error={fieldError('locationUrl')} required>
      <Input id="event-url" type="url" inputMode="url" value={draft.locationUrl} placeholder="https://" onChange={(e) => set('locationUrl', e.target.value)} disabled={busy} />
    </Field>
  );
  return (
    <Dialog open onOpenChange={(open) => { if (!open && !busy) onClose(); }}>
      <DialogContent title={event ? t('editEvent') : t('newEvent')} size="lg" closeLabel={tc('close')} onInteractOutside={(e) => e.preventDefault()}
        onEscapeKeyDown={(e) => { if (cropping.current) { e.preventDefault(); picker.current?.cancelCrop(); } }}>
        <form onSubmit={submit} noValidate className="grid gap-6">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="event-title" label={t('form.title')} error={fieldError('title')} required>
            <Input id="event-title" value={draft.title} maxLength={TITLE_MAX} onChange={(e) => set('title', e.target.value)} disabled={busy} />
          </Field>
          <div className="grid gap-6 sm:grid-cols-2">
            <Field htmlFor="event-when" label={t('form.when')} help={t('form.whenHelp')} error={fieldError('local')} required>
              <Input id="event-when" type="datetime-local" value={draft.local} onChange={(e) => onWhen(e.target.value)} disabled={busy} />
            </Field>
            <Field htmlFor="event-duration" label={t('form.duration')} error={fieldError('durationMinutes')}>
              <Select id="event-duration" value={String(draft.durationMinutes)} onValueChange={(v) => set('durationMinutes', Number(v))} disabled={busy}
                options={durations.map((m) => ({ value: String(m), label: durationLabel(m) }))} />
            </Field>
          </div>
          <Field htmlFor="event-timezone" label={t('form.timezone')} error={fieldError('timezone')}>
            <TimezoneSelect id="event-timezone" value={draft.timezone} onValueChange={(v) => set('timezone', v)} userZone={defaultTimezone} disabled={busy} />
          </Field>
          <RecurrenceFields draft={rec} onChange={(d) => { setRec(d); setRecSubmitted(false); }} startLocalDate={startDay} allowNone={!series}
            disabled={busy || (!!series && scope === 'THIS')} error={recSubmitted ? recCheck.error : null} fromHere={!!series && scope === 'ALL'} />
          {showAudience ? (
            <div className="grid gap-4">
              <span id="event-audience-label" className="text-sm font-medium text-fg-default">{t('form.audience')}</span>
              <RadioGroup aria-labelledby="event-audience-label" value={draft.audience} orientation="horizontal"
                // Las tres opciones se excluyen: al cambiar se descarta lo elegido en la otra (nunca viajan una cohorte y un paralelo a la vez).
                onValueChange={(v) => { setDraft((d) => ({ ...d, audience: v as EventDraft['audience'], cohortId: v === 'COHORT' ? d.cohortId : '', groupId: v === 'GROUP' ? d.groupId : '' })); setErrors((e) => ({ ...e, cohortId: undefined, groupId: undefined })); }}
                options={[{ value: 'ALL', label: courseId ? t('form.audienceCourse') : t('form.audienceInstitution'), disabled: audienceLocked },
                  ...(showCohorts ? [{ value: 'COHORT', label: t('form.audienceCohort'), disabled: audienceLocked }] : []),
                  ...(showGroups ? [{ value: 'GROUP', label: t('form.audienceGroup'), disabled: audienceLocked }] : [])]} />
              {draft.audience === 'COHORT' ? (
                <Field htmlFor="event-cohort" label={t('form.cohort')} error={fieldError('cohortId')} required>
                  <Select id="event-cohort" value={draft.cohortId} onValueChange={(v) => { set('cohortId', v); setErrors((e) => ({ ...e, cohortId: undefined })); }}
                    disabled={audienceLocked} invalid={!!errors.cohortId} placeholder="—" options={cohortOptions.map((c) => ({ value: c.id, label: c.name }))} />
                </Field>
              ) : null}
              {draft.audience === 'GROUP' ? (
                <Field htmlFor="event-group" label={t('form.group')} error={fieldError('groupId')} required>
                  <Select id="event-group" value={draft.groupId} onValueChange={(v) => { set('groupId', v); setErrors((e) => ({ ...e, groupId: undefined })); }}
                    disabled={audienceLocked} invalid={!!errors.groupId} placeholder="—" options={groupOptions.map((g) => ({ value: g.id, label: g.name }))} />
                </Field>
              ) : null}
            </div>
          ) : null}
          {courseId ? (
            <Field htmlFor="event-section" label={t('form.section')}>
              <Select id="event-section" value={draft.sectionId || NO_SECTION} onValueChange={(v) => set('sectionId', v === NO_SECTION ? '' : v)} disabled={busy}
                options={[{ value: NO_SECTION, label: t('form.sectionNone') }, ...sectionOptions]} />
            </Field>
          ) : null}
          <div className="grid gap-6 sm:grid-cols-2">
            <Field htmlFor="event-kind" label={t('form.locationKind')}>
              <Select id="event-kind" value={draft.locationKind} onValueChange={(v) => set('locationKind', v as LocationKind)} disabled={busy}
                options={[{ value: 'ONLINE', label: t('online') }, { value: 'IN_PERSON', label: t('inPerson') }]} />
            </Field>
            {showMeetingChoice ? (
              <div className="grid gap-4">
                <span id="event-meeting-label" className="text-sm font-medium text-fg-default">{t('form.meeting')}</span>
                <RadioGroup aria-labelledby="event-meeting-label" value={draft.meeting} onValueChange={(v) => set('meeting', v as EventDraft['meeting'])}
                  options={[{ value: 'EXTERNAL', label: t('form.meetingExternal'), disabled: busy },
                    { value: 'PLATFORM', label: t('form.meetingPlatform'), description: t('form.meetingPlatformHelp'), disabled: busy }]} />
              </div>
            ) : online ? urlField : (
              <Field htmlFor="event-address" label={t('form.locationAddress')} error={fieldError('locationAddress')} required>
                <Input id="event-address" value={draft.locationAddress} maxLength={ADDRESS_MAX} onChange={(e) => set('locationAddress', e.target.value)} disabled={busy} />
              </Field>
            )}
          </div>
          {showMeetingChoice && draft.meeting === 'EXTERNAL' ? urlField : null}
          <div className="grid gap-3">
            <label htmlFor="event-description" className="text-sm font-medium text-fg-default">{t('form.description')}</label>
            <Composer id="event-description" label={t('form.description')} value={draft.description} onChange={(v) => set('description', v)} maxLength={DESCRIPTION_MAX}
              minRows={3} invalid={!!errors.description} disabled={busy} placeholder={t('form.descriptionPlaceholder')}
              describedBy={errors.description ? 'event-description-error' : undefined} />
            {errors.description ? <p id="event-description-error" role="alert" className="px-2 text-sm text-status-danger-fg">{fieldError('description')}</p> : null}
          </div>
          <CoverPicker ref={picker} id="event-cover" value={cover} onCroppingChange={(c) => { cropping.current = c; if (!c) setCoverError(undefined); }}
            onChange={(next) => { setCover(next); setCoverError(undefined); }} currentUrl={event?.coverUrl ?? null}
            error={coverError} disabled={busy} />
          {series ? (
            <div className="grid gap-4">
              <span id="event-scope-label" className="text-sm font-medium text-fg-default">{t('recurrence.scope')}</span>
              <RadioGroup aria-labelledby="event-scope-label" value={scope} onValueChange={(v) => changeScope(v as EditScope)}
                options={[{ value: 'THIS', label: t('recurrence.scopeThis'), disabled: busy }, { value: 'ALL', label: t('recurrence.scopeAll'), disabled: busy }]} />
              {regenerates ? <Alert tone="info">{t('recurrence.regenerateWarning')}</Alert> : null}
            </div>
          ) : null}
          <div className="flex justify-end gap-4">
            <Button variant="ghost" onClick={onClose} disabled={busy}>{tc('cancel')}</Button>
            <Button type="submit" loading={busy}>{busy ? t('form.saving') : t('form.save')}</Button>
          </div>
        </form>
        <AlertDialog open={confirmingSwitch} onOpenChange={setConfirmingSwitch}>
          {confirmingSwitch ? <AlertDialogContent title={t('form.meetingSwitchTitle')} description={t('form.meetingSwitchConfirm')} confirmLabel={t('form.save')} cancelLabel={tc('cancel')}
            onConfirm={async () => { setConfirmingSwitch(false); await submit(null, true); }} /> : null}
        </AlertDialog>
      </DialogContent>
    </Dialog>
  );
}
