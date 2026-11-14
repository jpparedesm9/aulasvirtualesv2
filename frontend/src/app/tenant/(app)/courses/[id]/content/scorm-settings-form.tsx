'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Field, Input, Select, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { fieldProblems, scormErrorMessage } from '@/lib/scorm/errors';
import { useSaveScorm } from '@/lib/scorm/hooks';
import { SETTINGS_FIELDS, SETTINGS_LIMITS, settingsFrom, toPatch, UNLIMITED, validateSettings, type SettingsErrors, type SettingsField, type SettingsState } from '@/lib/scorm/settings-form';
import { ATTEMPT_METHODS, COMPLETIONS, SCORE_METHODS, type AttemptMethod, type CompletionRule, type ScormActivity, type ScoreMethod } from '@/lib/scorm/types';

/** Campo del cuerpo del servidor → campo del formulario. */
const SERVER_FIELD: Record<string, SettingsField> = {
  title: 'title', openAt: 'openAt', closeAt: 'closeAt', maxAttempts: 'maxAttempts', scoreMethod: 'scoreMethod', attemptMethod: 'attemptMethod', maxPoints: 'maxPoints', completion: 'completion',
};

/** Pestaña «Configuración» de la actividad SCORM. Sin permiso de edición o con el periodo cerrado, solo se consulta. */
export function ScormSettingsForm({ courseId, activity }: { courseId: string; activity: ScormActivity }) {
  const t = useTranslations('scorm.settings');
  const tm = useTranslations('scorm.methods');
  const te = useTranslations('scorm.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const id = (k: string) => `${uid}-${k}`;
  const save = useSaveScorm(courseId, activity.itemId);
  const editable = activity.canEdit && !activity.readOnly;
  const disabled = !editable || save.isPending;
  // Lo último guardado: el `PATCH` lleva solo lo que esta persona cambió respecto de ello (ausente = sin cambio, `null` = quitar).
  const [saved, setSaved] = useState<SettingsState>(() => settingsFrom(activity));
  const [form, setForm] = useState<SettingsState>(saved);
  const [errors, setErrors] = useState<SettingsErrors>({});
  const [formError, setFormError] = useState<string | null>(null);
  // El primer campo con error recibe el foco cuando el formulario ya no está deshabilitado por el envío.
  const [focusTick, setFocusTick] = useState(0);
  const toFocus = useRef<SettingsField | null>(null);
  useEffect(() => {
    if (focusTick === 0 || save.isPending || !toFocus.current) return;
    document.getElementById(`${uid}-${toFocus.current}`)?.focus();
    toFocus.current = null;
  }, [focusTick, save.isPending, uid]);

  const update = (patch: Partial<SettingsState>, fields: SettingsField[] = []) => {
    setForm((f) => ({ ...f, ...patch }));
    if (fields.length) setErrors((old) => Object.fromEntries(Object.entries(old).filter(([k]) => !fields.includes(k as SettingsField))));
  };
  const showErrors = (next: SettingsErrors) => {
    setErrors(next);
    toFocus.current = SETTINGS_FIELDS.find((k) => next[k]) ?? null;
    setFocusTick((n) => n + 1);
  };

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (disabled) return;
    const local = validateSettings(form);
    setFormError(null);
    if (Object.keys(local).length) { setFormError(t('fixErrors')); showErrors(local); return; }
    setErrors({});
    const patch = toPatch(form, saved);
    if (Object.keys(patch).length === 0) { toast({ title: t('nothingToSave'), tone: 'info' }); return; }
    try {
      const done = await save.mutateAsync(patch);
      const next = settingsFrom(done);
      setSaved(next);
      setForm(next);
      toast({ title: t('saved'), tone: 'success' });
    } catch (e) {
      const server: SettingsErrors = {};
      for (const p of fieldProblems(e)) { const f = SERVER_FIELD[p.field]; if (f) server[f] = p.reason; }
      if (isApiError(e) && e.code === 'VALIDATION' && Object.keys(server).length) { setFormError(t('fixErrors')); showErrors(server); }
      else setFormError(scormErrorMessage(e, te));
    }
  };

  /** El texto del error de un campo según su motivo. */
  const message = (field: SettingsField): string | undefined => {
    const reason = errors[field];
    if (!reason) return undefined;
    if (field === 'openAt' || field === 'closeAt') return t(reason === 'beforeOpen' ? 'errors.beforeOpen' : 'errors.invalidDate');
    if (field === 'scoreMethod' || field === 'attemptMethod' || field === 'completion') return t('errors.invalid');
    return t(`errors.${field}`);
  };

  const attempts = [...Array.from({ length: SETTINGS_LIMITS.attempts }, (_, i) => ({ value: String(i + 1), label: String(i + 1) })), { value: UNLIMITED, label: t('unlimited') }];

  return (
    <form onSubmit={submit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor={id('title')} label={t('title')} error={message('title')} required requiredLabel={tc('required')}>
        <Input id={id('title')} value={form.title} maxLength={SETTINGS_LIMITS.title} disabled={disabled} onChange={(e) => update({ title: e.target.value }, ['title'])} />
      </Field>

      <div className="grid gap-7 sm:grid-cols-2">
        <Field htmlFor={id('openAt')} label={t('openAt')} help={t('openAtHelp')} error={message('openAt')}>
          <Input id={id('openAt')} type="datetime-local" value={form.openAt} disabled={disabled} onChange={(e) => update({ openAt: e.target.value }, ['openAt', 'closeAt'])} />
        </Field>
        <Field htmlFor={id('closeAt')} label={t('closeAt')} help={t('closeAtHelp')} error={message('closeAt')}>
          <Input id={id('closeAt')} type="datetime-local" value={form.closeAt} disabled={disabled} onChange={(e) => update({ closeAt: e.target.value }, ['closeAt'])} />
        </Field>
      </div>

      <div className="grid gap-7 sm:grid-cols-2">
        <Field htmlFor={id('maxAttempts')} label={t('attempts')} error={message('maxAttempts')}>
          <Select id={id('maxAttempts')} value={form.attempts} options={attempts} disabled={disabled} onValueChange={(v) => update({ attempts: v }, ['maxAttempts'])} />
        </Field>
        <Field htmlFor={id('maxPoints')} label={t('maxPoints')} help={t('maxPointsHelp')} error={message('maxPoints')} required requiredLabel={tc('required')}>
          <Input id={id('maxPoints')} inputMode="decimal" value={form.maxPoints} disabled={disabled} onChange={(e) => update({ maxPoints: e.target.value }, ['maxPoints'])} />
        </Field>
        <Field htmlFor={id('scoreMethod')} label={t('scoreMethod')} help={t('scoreMethodHelp')} error={message('scoreMethod')}>
          <Select id={id('scoreMethod')} value={form.scoreMethod} options={SCORE_METHODS.map((m) => ({ value: m, label: tm(`score.${m}`) }))} disabled={disabled}
            onValueChange={(v) => update({ scoreMethod: v as ScoreMethod }, ['scoreMethod'])} />
        </Field>
        <Field htmlFor={id('attemptMethod')} label={t('attemptMethod')} error={message('attemptMethod')}>
          <Select id={id('attemptMethod')} value={form.attemptMethod} options={ATTEMPT_METHODS.map((m) => ({ value: m, label: tm(`attempt.${m}`) }))} disabled={disabled}
            onValueChange={(v) => update({ attemptMethod: v as AttemptMethod }, ['attemptMethod'])} />
        </Field>
        <Field htmlFor={id('completion')} label={t('completion')} error={message('completion')}>
          <Select id={id('completion')} value={form.completion} options={COMPLETIONS.map((m) => ({ value: m, label: tm(`completion.${m}`) }))} disabled={disabled}
            onValueChange={(v) => update({ completion: v as CompletionRule }, ['completion'])} />
        </Field>
      </div>

      {editable ? <div><Button type="submit" loading={save.isPending}>{t('save')}</Button></div> : null}
    </form>
  );
}
