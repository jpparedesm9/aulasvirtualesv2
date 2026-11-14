'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { Alert, Button, Checkbox, Field, FormMessage, Input, Select, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { fieldProblems, quizErrorMessage } from '@/lib/quiz/errors';
import { useSaveQuiz } from '@/lib/quiz/hooks';
import {
  SERVER_SETTINGS_FIELD, SETTINGS_FIELDS, SETTINGS_LIMITS, settingsFrom, toPatch, UNLIMITED, validateSettings, type ReviewExtras, type SettingsErrors, type SettingsField,
  type SettingsState,
} from '@/lib/quiz/settings-form';
import { GRADE_METHODS, PAGINGS, type GradeMethod, type Paging, type QuizDto } from '@/lib/quiz/types';

const EXTRAS: readonly (keyof ReviewExtras)[] = ['correctness', 'rightAnswer', 'feedback'];

/** Pestaña «Configuración» del cuestionario (spec §6). Sin permiso de edición o con el periodo cerrado, solo se consulta. */
export function QuizSettingsForm({ courseId, quiz }: { courseId: string; quiz: QuizDto }) {
  const t = useTranslations('quiz.settings');
  const tm = useTranslations('quiz.methods');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const id = (k: string) => `${uid}-${k}`;
  const save = useSaveQuiz(courseId, quiz.itemId);
  const editable = quiz.canEdit && !quiz.readOnly;
  const disabled = !editable || save.isPending;
  const [form, setForm] = useState<SettingsState>(() => settingsFrom(quiz));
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
    try {
      await save.mutateAsync(toPatch(form));
      toast({ title: t('saved'), tone: 'success' });
    } catch (e) {
      const server: SettingsErrors = {};
      for (const p of fieldProblems(e)) { const f = SERVER_SETTINGS_FIELD[p.field]; if (f) server[f] = p.reason; }
      if (isApiError(e) && e.code === 'VALIDATION' && Object.keys(server).length) { setFormError(t('fixErrors')); showErrors(server); }
      else setFormError(quizErrorMessage(e, te, 'quiz'));
    }
  };

  /** El texto del error de un campo según su motivo. */
  const message = (field: SettingsField): string | undefined => {
    const reason = errors[field];
    if (!reason) return undefined;
    if (field === 'openAt' || field === 'closeAt') return t(reason === 'beforeOpen' ? 'errors.beforeOpen' : 'errors.invalidDate');
    if (field === 'review') return t(reason === 'needsCloseDate' ? 'errors.needsCloseDate' : 'errors.invalid');
    if (field === 'gradeMethod' || field === 'paging') return t('errors.invalid');
    return t(`errors.${field}`);
  };

  const hasClose = form.closeAt.trim() !== '';
  // Sin cierre no se puede elegir; si ya estaba marcada sigue activa para poder desmarcarla (y el envío explica qué falta).
  const onlyAfterCloseBlocked = !hasClose && !form.marksOnlyAfterClose;
  const reviewHelpId = `${id('review')}-help`;
  const reviewErrorId = `${id('review')}-error`;
  const attempts = [...Array.from({ length: SETTINGS_LIMITS.attempts }, (_, i) => ({ value: String(i + 1), label: String(i + 1) })), { value: UNLIMITED, label: t('unlimited') }];

  const momentGroup = (moment: 'afterAttempt' | 'afterClose') => (
    <fieldset className="grid gap-4">
      <legend className="mb-3 text-sm font-medium text-fg-default">{t(moment)}</legend>
      {EXTRAS.map((k) => (
        <Checkbox key={k} id={id(`${moment}-${k}`)} checked={form[moment][k]} disabled={disabled} label={t(k)}
          onCheckedChange={(v) => update({ [moment]: { ...form[moment], [k]: v } } as Partial<SettingsState>)} />
      ))}
    </fieldset>
  );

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
          <Input id={id('closeAt')} type="datetime-local" value={form.closeAt} disabled={disabled} onChange={(e) => update({ closeAt: e.target.value }, ['closeAt', 'review'])} />
        </Field>
      </div>

      <div className="grid gap-7 sm:grid-cols-2">
        <Field htmlFor={id('timeLimit')} label={t('timeLimit')} help={t('timeLimitHelp')} error={message('timeLimit')}>
          <Input id={id('timeLimit')} type="number" inputMode="numeric" min={1} max={SETTINGS_LIMITS.timeLimit} value={form.timeLimit} disabled={disabled}
            onChange={(e) => update({ timeLimit: e.target.value }, ['timeLimit'])} />
        </Field>
        <Field htmlFor={id('maxAttempts')} label={t('attempts')} error={message('maxAttempts')}>
          <Select id={id('maxAttempts')} value={form.attempts} options={attempts} disabled={disabled} onValueChange={(v) => update({ attempts: v }, ['maxAttempts'])} />
        </Field>
        <Field htmlFor={id('gradeMethod')} label={t('gradeMethod')} error={message('gradeMethod')}>
          <Select id={id('gradeMethod')} value={form.gradeMethod} options={GRADE_METHODS.map((m) => ({ value: m, label: tm(m) }))} disabled={disabled}
            onValueChange={(v) => update({ gradeMethod: v as GradeMethod }, ['gradeMethod'])} />
        </Field>
        <Field htmlFor={id('maxPoints')} label={t('maxPoints')} help={t('maxPointsHelp')} error={message('maxPoints')} required requiredLabel={tc('required')}>
          <Input id={id('maxPoints')} inputMode="decimal" value={form.maxPoints} disabled={disabled} onChange={(e) => update({ maxPoints: e.target.value }, ['maxPoints'])} />
        </Field>
        <Field htmlFor={id('password')} label={t('password')} help={t('passwordHelp')} error={message('password')}>
          <Input id={id('password')} value={form.password} maxLength={SETTINGS_LIMITS.password} autoComplete="off" disabled={disabled}
            onChange={(e) => update({ password: e.target.value }, ['password'])} />
        </Field>
        <Field htmlFor={id('paging')} label={t('paging')} error={message('paging')}>
          <Select id={id('paging')} value={form.paging} options={PAGINGS.map((p) => ({ value: p, label: t(`pagingOptions.${p}`) }))} disabled={disabled}
            onValueChange={(v) => update({ paging: v as Paging }, ['paging'])} />
        </Field>
      </div>

      <fieldset className="grid gap-4">
        <legend className="mb-3 text-sm font-medium text-fg-default">{t('shuffle')}</legend>
        <Checkbox id={id('shuffleQuestions')} checked={form.shuffleQuestions} disabled={disabled} label={t('shuffleQuestions')} onCheckedChange={(v) => update({ shuffleQuestions: v })} />
        <Checkbox id={id('shuffleOptions')} checked={form.shuffleOptions} disabled={disabled} label={t('shuffleOptions')} onCheckedChange={(v) => update({ shuffleOptions: v })} />
      </fieldset>

      <fieldset className="grid gap-6">
        <legend className="mb-3 text-base font-semibold text-fg-primary">{t('review')}</legend>
        <div className="grid gap-2">
          <Checkbox id={id('review')} checked={form.marksOnlyAfterClose} disabled={disabled || onlyAfterCloseBlocked} label={t('marksOnlyAfterClose')}
            aria-describedby={[reviewHelpId, errors.review ? reviewErrorId : null].filter(Boolean).join(' ')} aria-invalid={Boolean(errors.review) || undefined}
            onCheckedChange={(v) => update({ marksOnlyAfterClose: v }, ['review'])} />
          <FormMessage id={reviewHelpId} className="pl-12">{t(hasClose ? 'marksOnlyAfterCloseHelp' : 'marksOnlyAfterCloseDisabled')}</FormMessage>
          {errors.review ? <FormMessage id={reviewErrorId} tone="error" className="pl-12">{message('review')}</FormMessage> : null}
        </div>
        <div className="grid gap-6 sm:grid-cols-2">
          {momentGroup('afterAttempt')}
          {momentGroup('afterClose')}
        </div>
      </fieldset>

      {editable ? <div><Button type="submit" loading={save.isPending}>{t('save')}</Button></div> : null}
    </form>
  );
}
