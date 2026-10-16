'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Dialog, DialogContent, Field, Input, Select } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { uploadEventCover } from '@/lib/calendar/cover';
import { useCreateEvent, useUpdateEvent } from '@/lib/calendar/hooks';
import type { EventView, LocationKind } from '@/lib/calendar/types';
import { Composer } from '../community/composer';
import { CoverPicker, type PickedCover } from './cover-picker';
import { ADDRESS_MAX, DESCRIPTION_MAX, DURATIONS, TITLE_MAX, changedFields, draftFrom, validateDraft, type DraftErrors, type EventDraft } from './event-form';
import { TimezoneSelect } from './timezone-select';

export interface EventDialogProps {
  /** Curso del evento; `null` = evento de la institución. */
  courseId: string | null;
  /** Sin `event`, crea uno nuevo. */
  event?: EventView;
  /** Zona con la que arranca el formulario (la del usuario). */
  defaultTimezone: string;
  onClose(): void;
  onSaved(e: EventView): void;
}

/** Códigos del backend con mensaje propio en `calendar.errors`; el resto, el genérico. */
const KNOWN_ERRORS = new Set(['EVENT_INVALID_WINDOW', 'EVENT_LOCATION_INVALID', 'EVENT_LOCATION_REQUIRED', 'EVENT_TIMEZONE_INVALID', 'EVENT_COVER_INVALID',
  'QUOTA_EXCEEDED', 'FORBIDDEN', 'NOT_FOUND']);
const MAX: Partial<Record<keyof EventDraft, number>> = { title: TITLE_MAX, locationAddress: ADDRESS_MAX, description: DESCRIPTION_MAX };

/**
 * Crear o editar un evento: título, fecha y hora de pared en la zona elegida (se envía en UTC), duración, zona, lugar (enlace https o
 * dirección), descripción y portada. Al editar solo se envían los campos cambiados. Si la API rechaza, el borrador se conserva.
 */
export function EventDialog({ courseId, event, defaultTimezone, onClose, onSaved }: EventDialogProps) {
  const t = useTranslations('calendar');
  const tc = useTranslations('common');
  const create = useCreateEvent(courseId);
  const update = useUpdateEvent(event?.id ?? '');
  const [draft, setDraft] = useState<EventDraft>(() => draftFrom(event, defaultTimezone));
  const [cover, setCover] = useState<PickedCover | null>(null);
  // La portada ya subida en un intento anterior (el guardado falló después) no se vuelve a subir.
  const uploaded = useRef<{ file: File; assetId: string } | null>(null);
  const [errors, setErrors] = useState<DraftErrors>({});
  const [coverError, setCoverError] = useState<string | undefined>();
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // `busy` se lee de la clausura (un segundo clic en el mismo render lo vería falso): el cerrojo síncrono evita guardar dos veces.
  const locked = useRef(false);
  const controller = useRef<AbortController | null>(null);
  useEffect(() => () => controller.current?.abort(), []);

  const set = <K extends keyof EventDraft>(key: K, value: EventDraft[K]) => setDraft((d) => ({ ...d, [key]: value }));
  const fieldError = (key: keyof EventDraft) => (errors[key] ? t(errors[key], { max: MAX[key] ?? 0 }) : undefined);
  // La duración que ya tuviera el evento (creada por la API con otro valor) sigue siendo elegible.
  const durations = event && !DURATIONS.includes(event.durationMinutes) ? [...DURATIONS, event.durationMinutes].sort((a, b) => a - b) : DURATIONS;
  const durationLabel = (m: number) => (m < 60 ? t('minutes', { count: m }) : m % 60 ? t('form.hoursMinutes', { hours: Math.floor(m / 60), minutes: m % 60 }) : t('form.hours', { count: m / 60 }));

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (locked.current) return;
    const { errors: next, input } = validateDraft(draft, durations);
    setErrors(next);
    setFormError(null);
    setCoverError(undefined);
    if (!input) return;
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
        view = Object.keys(diff).length === 0 ? event : await update.mutateAsync({ partial: diff, scope: 'THIS' });
      } else {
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

  const online = draft.locationKind === 'ONLINE';
  return (
    <Dialog open onOpenChange={(open) => { if (!open && !busy) onClose(); }}>
      <DialogContent title={event ? t('editEvent') : t('newEvent')} size="lg" closeLabel={tc('close')} onInteractOutside={(e) => e.preventDefault()}>
        <form onSubmit={submit} noValidate className="grid gap-6">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="event-title" label={t('form.title')} error={fieldError('title')} required>
            <Input id="event-title" value={draft.title} maxLength={TITLE_MAX} onChange={(e) => set('title', e.target.value)} disabled={busy} />
          </Field>
          <div className="grid gap-6 sm:grid-cols-2">
            <Field htmlFor="event-when" label={t('form.when')} help={t('form.whenHelp')} error={fieldError('local')} required>
              <Input id="event-when" type="datetime-local" value={draft.local} onChange={(e) => set('local', e.target.value)} disabled={busy} />
            </Field>
            <Field htmlFor="event-duration" label={t('form.duration')} error={fieldError('durationMinutes')}>
              <Select id="event-duration" value={String(draft.durationMinutes)} onValueChange={(v) => set('durationMinutes', Number(v))} disabled={busy}
                options={durations.map((m) => ({ value: String(m), label: durationLabel(m) }))} />
            </Field>
          </div>
          <Field htmlFor="event-timezone" label={t('form.timezone')} error={fieldError('timezone')}>
            <TimezoneSelect id="event-timezone" value={draft.timezone} onValueChange={(v) => set('timezone', v)} userZone={defaultTimezone} disabled={busy} />
          </Field>
          <div className="grid gap-6 sm:grid-cols-2">
            <Field htmlFor="event-kind" label={t('form.locationKind')}>
              <Select id="event-kind" value={draft.locationKind} onValueChange={(v) => set('locationKind', v as LocationKind)} disabled={busy}
                options={[{ value: 'ONLINE', label: t('online') }, { value: 'IN_PERSON', label: t('inPerson') }]} />
            </Field>
            {online ? (
              <Field htmlFor="event-url" label={t('form.locationUrl')} help={t('form.locationUrlHelp')} error={fieldError('locationUrl')} required>
                <Input id="event-url" type="url" inputMode="url" value={draft.locationUrl} placeholder="https://" onChange={(e) => set('locationUrl', e.target.value)} disabled={busy} />
              </Field>
            ) : (
              <Field htmlFor="event-address" label={t('form.locationAddress')} error={fieldError('locationAddress')} required>
                <Input id="event-address" value={draft.locationAddress} maxLength={ADDRESS_MAX} onChange={(e) => set('locationAddress', e.target.value)} disabled={busy} />
              </Field>
            )}
          </div>
          <div className="grid gap-3">
            <label htmlFor="event-description" className="text-sm font-medium text-fg-default">{t('form.description')}</label>
            <Composer id="event-description" label={t('form.description')} value={draft.description} onChange={(v) => set('description', v)} maxLength={DESCRIPTION_MAX}
              minRows={3} invalid={!!errors.description} disabled={busy} placeholder={t('form.descriptionPlaceholder')}
              describedBy={errors.description ? 'event-description-error' : undefined} />
            {errors.description ? <p id="event-description-error" role="alert" className="px-2 text-sm text-status-danger-fg">{fieldError('description')}</p> : null}
          </div>
          <CoverPicker id="event-cover" value={cover} onChange={(next) => { setCover(next); setCoverError(undefined); }} currentUrl={event?.coverUrl ?? null}
            error={coverError} disabled={busy} />
          <div className="flex justify-end gap-4">
            <Button variant="ghost" onClick={onClose} disabled={busy}>{tc('cancel')}</Button>
            <Button type="submit" loading={busy}>{busy ? t('form.saving') : t('form.save')}</Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}
