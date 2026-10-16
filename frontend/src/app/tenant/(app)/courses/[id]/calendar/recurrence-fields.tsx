'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useId } from 'react';
import { Field, Input, Select } from '@/components/ui';
import { WEEKDAYS, recurrenceSummary, validateRecurrence, weekdayOf, type RecurrenceDraft, type RepeatKind } from '@/lib/calendar/recurrence';
import type { Weekday } from '@/lib/calendar/types';
import { cn } from '@/lib/utils/cn';

export interface RecurrenceFieldsProps {
  draft: RecurrenceDraft;
  onChange(d: RecurrenceDraft): void;
  /** 'yyyy-mm-dd' del inicio del evento; vacío mientras no se haya elegido la fecha. */
  startLocalDate: string;
  disabled?: boolean;
  /** Clave (relativa a `calendar`) del error de validación de la regla. */
  error?: string | null;
  /** Editando una serie: el número de veces cuenta desde este evento. */
  fromHere?: boolean;
  /** `false` quita «No se repite» (una serie que ya existe no se convierte en un evento suelto desde aquí). */
  allowNone?: boolean;
}

const INTERVALS = [1, 2, 3, 4];
const MARKER = '\u0000';

/**
 * Bloque «Repetir» del diálogo de evento: frecuencia, cada cuánto, días de la semana, fin (fecha o número de veces) y un resumen en lenguaje natural.
 * No valida por su cuenta: el error lo decide quien lo monta (`validateRecurrence` al enviar).
 */
export function RecurrenceFields({ draft, onChange, startLocalDate, disabled, error, fromHere, allowNone = true }: RecurrenceFieldsProps) {
  const t = useTranslations('calendar');
  const locale = useLocale();
  const uid = useId();
  const hasDate = startLocalDate.length > 0;
  const off = disabled || !hasDate;
  const set = (patch: Partial<RecurrenceDraft>) => onChange({ ...draft, ...patch });

  const startDay = hasDate ? weekdayOf(startLocalDate) : null;
  const dayName = (w: Weekday, width: 'long' | 'narrow') =>
    new Intl.DateTimeFormat(locale, { weekday: width, timeZone: 'UTC' }).format(new Date(Date.UTC(2024, 0, 1 + WEEKDAYS.indexOf(w))));
  const toggle = (w: Weekday) => set({ weekdays: draft.weekdays.includes(w) ? draft.weekdays.filter((x) => x !== w) : [...draft.weekdays, w] });

  const checked = validateRecurrence(draft, startLocalDate);
  const summary = hasDate && draft.kind !== 'NONE' && checked.value
    ? recurrenceSummary(checked.value, startLocalDate, t, locale)
    : null;

  // «Tras [N] veces»: el número es un campo, así que el mensaje se parte en lo que va antes y después de él.
  const [before = '', after = ''] = t(fromHere ? 'recurrence.endsAfterFromHere' : 'recurrence.endsAfter', { n: MARKER }).split(MARKER);
  const kinds: { value: RepeatKind; label: string }[] = [
    ...(allowNone ? [{ value: 'NONE' as const, label: t('recurrence.none') }] : []),
    { value: 'DAILY', label: t('recurrence.daily') },
    { value: 'WEEKLY', label: t('recurrence.weekly') },
    { value: 'MONTHLY', label: t('recurrence.monthly') },
  ];
  const radio = 'size-6 shrink-0 accent-accent focus-visible:focus-ring disabled:cursor-not-allowed';

  return (
    <div className="grid gap-5">
      <div className="grid gap-6 sm:grid-cols-2">
        <Field htmlFor={`${uid}-kind`} label={t('recurrence.repeat')} help={hasDate ? undefined : t('recurrence.pickDateFirst')}>
          <Select id={`${uid}-kind`} value={draft.kind} onValueChange={(v) => set({ kind: v as RepeatKind })} disabled={off} options={kinds} />
        </Field>
        {draft.kind !== 'NONE' ? (
          <Field htmlFor={`${uid}-interval`} label={t('recurrence.every')}>
            <Select id={`${uid}-interval`} value={String(draft.interval)} onValueChange={(v) => set({ interval: Number(v) })} disabled={off}
              options={INTERVALS.map((n) => ({ value: String(n), label: String(n) }))} />
          </Field>
        ) : null}
      </div>

      {draft.kind === 'WEEKLY' ? (
        <div className="grid gap-4">
          <span id={`${uid}-days`} className="text-sm font-medium text-fg-default">{t('recurrence.weekdays')}</span>
          <div role="group" aria-labelledby={`${uid}-days`} className="flex flex-wrap gap-3">
            {WEEKDAYS.map((w) => {
              const pressed = w === startDay || draft.weekdays.includes(w);
              return (
                <button key={w} type="button" aria-pressed={pressed} aria-label={dayName(w, 'long')} disabled={off || w === startDay} onClick={() => toggle(w)}
                  className={cn('inline-flex size-control items-center justify-center rounded-full border text-sm font-medium transition-colors duration-150 focus-visible:focus-ring disabled:cursor-not-allowed',
                    pressed ? 'border-accent bg-accent text-fg-on-brand' : 'border-border-subtle bg-bg-surface text-fg-default hover:border-border-default',
                    off && 'opacity-60')}>
                  <span aria-hidden className="uppercase">{dayName(w, 'narrow')}</span>
                </button>
              );
            })}
          </div>
        </div>
      ) : null}

      {draft.kind !== 'NONE' ? (
        <fieldset className="grid gap-4">
          <legend className="mb-4 text-sm font-medium text-fg-default">{t('recurrence.ends')}</legend>
          <div className="flex flex-wrap items-center gap-4">
            <input type="radio" id={`${uid}-until-radio`} name={`${uid}-end`} className={radio} checked={draft.endKind === 'UNTIL'} disabled={off} onChange={() => set({ endKind: 'UNTIL' })} />
            <label htmlFor={`${uid}-until-radio`} className="text-sm text-fg-default">{t('recurrence.endsOn')}</label>
            <Input type="date" aria-label={`${t('recurrence.ends')} ${t('recurrence.endsOn').toLowerCase()}`} value={draft.until} className="w-auto"
              onChange={(e) => set({ until: e.target.value, endKind: 'UNTIL' })} disabled={off} />
          </div>
          <div className="flex flex-wrap items-center gap-4">
            <input type="radio" id={`${uid}-count-radio`} name={`${uid}-end`} className={radio} checked={draft.endKind === 'COUNT'} disabled={off} onChange={() => set({ endKind: 'COUNT' })} />
            <label htmlFor={`${uid}-count-radio`} className="text-sm text-fg-default">{before.trim()}</label>
            <Input type="number" inputMode="numeric" min={1} max={100} aria-label={`${before}${after}`.replace(/\s+/g, ' ').trim()} className="w-24"
              value={Number.isFinite(draft.count) ? draft.count : ''} onChange={(e) => set({ count: e.target.value === '' ? Number.NaN : Number(e.target.value), endKind: 'COUNT' })} disabled={off} />
            <span className="text-sm text-fg-default">{after.trim()}</span>
          </div>
        </fieldset>
      ) : null}

      {error ? <p role="alert" className="text-sm text-status-danger-fg">{t(error)}</p> : null}
      <p aria-live="polite" className="min-h-[1.25rem] text-sm text-fg-muted">{summary}</p>
    </div>
  );
}
