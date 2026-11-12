'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useState, type FormEvent } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Button, Card, CardContent, CardHeader, Checkbox, Field, Input, Select, Textarea, useToast } from '@/components/ui';
import { PeriodSelect } from '@/components/app/period-select';
import { api } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { CategoryDto, CourseDto } from '@/lib/api/types';
import { periodErrorMessage } from '@/lib/periods/errors';
import { toIsoOrNull, toLocalInput } from '@/lib/utils/datetime';

const ROOT = '__root';

/** Horas del curso: vacío = sin horas; si no, múltiplos de 0,5 entre 0,5 y 9999 (coma o punto decimal). `undefined` = no válido. */
function parseHours(text: string): number | null | undefined {
  const raw = text.trim().replace(',', '.');
  if (!raw) return null;
  const n = Number(raw);
  return Number.isFinite(n) && n >= 0.5 && n <= 9999 && Number.isInteger(n * 2) ? n : undefined;
}
const hoursText = (h: number | null | undefined) => (h == null ? '' : String(h).replace('.', ','));

/** Solo viaja si cambió: reenviar un periodo cerrado que el curso ya tenía daría `PERIOD_CLOSED`. */
const periodChange = (current: string | null, next: string) => (next === (current ?? '') ? {} : next ? { periodId: next } : { clearPeriod: true });

export function SettingsPanel({ course, categories, canDelete }: { course: CourseDto; categories: CategoryDto[]; canDelete: boolean }) {
  const t = useTranslations('courses');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const tp = useTranslations('periods.errors');
  const ta = useTranslations('auth');
  const { toast } = useToast();
  const qc = useQueryClient();
  const router = useRouter();
  const navigate = useNavigate();
  const [fullName, setFullName] = useState(course.fullName);
  const [shortName, setShortName] = useState(course.shortName);
  const [summary, setSummary] = useState(course.summary);
  const [visible, setVisible] = useState(course.visible);
  const [startAt, setStartAt] = useState(toLocalInput(course.startAt));
  const [endAt, setEndAt] = useState(toLocalInput(course.endAt));
  const [category, setCategory] = useState(course.categoryId ?? ROOT);
  const [hours, setHours] = useState(hoursText(course.hours));
  const [period, setPeriod] = useState(course.periodId ?? '');
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [confirming, setConfirming] = useState(false);

  // Los 409 del periodo: elegir uno cerrado, o que el del curso se cerrara con esta pantalla abierta.
  const periodError = (e: unknown) => (isApiError(e) && (e.code === 'PERIOD_CLOSED' || e.code === 'COURSE_READ_ONLY') ? periodErrorMessage(e, tp, te('generic')) : null);
  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    const start = toIsoOrNull(startAt);
    const end = toIsoOrNull(endAt);
    if (!fullName.trim() || !shortName.trim()) { setError(ta('fieldRequired')); return; }
    if (start && end && end <= start) { setError(t('datesInvalid')); return; }
    const parsedHours = parseHours(hours);
    if (parsedHours === undefined) { setError(t('hoursInvalid')); return; }
    setPending(true); setError(null);
    try {
      await api.patch(`tenant/courses/${course.id}`, {
        fullName: fullName.trim(), shortName: shortName.trim(), summary, visible,
        startAt: start ?? undefined, endAt: end ?? undefined, clearDates: !start && !end && (course.startAt !== null || course.endAt !== null),
        ...periodChange(course.periodId, period),
        ...(parsedHours !== null ? { hours: parsedHours } : course.hours != null ? { clearHours: true } : {}),
      });
      if (category !== (course.categoryId ?? ROOT)) await api.post(`tenant/courses/${course.id}/move`, { categoryId: category === ROOT ? null : category });
      await Promise.all([qc.invalidateQueries({ queryKey: ['course', course.id] }), qc.invalidateQueries({ queryKey: ['courses'] })]);
      toast({ title: t('saved'), tone: 'success' });
      router.refresh();
    } catch (e) {
      setError(isApiError(e) && e.code === 'CONFLICT' ? t('duplicate') : periodError(e) ?? te('generic'));
    } finally { setPending(false); }
  };
  const remove = async () => {
    await api.delete(`tenant/courses/${course.id}`);
    await qc.invalidateQueries({ queryKey: ['courses'] });
    toast({ title: t('deleted'), tone: 'success' });
    navigate.replace('/courses');
    router.refresh();
  };

  return (
    <div className="flex flex-col gap-8">
      <form onSubmit={submit} noValidate className="grid gap-7 sm:max-w-2xl">
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <Field htmlFor="cs-full" label={t('fullName')} required requiredLabel={tc('required')}><Input id="cs-full" value={fullName} onChange={(e) => setFullName(e.target.value)} maxLength={255} /></Field>
        <Field htmlFor="cs-short" label={t('shortName')} help={t('shortNameHelp')} required requiredLabel={tc('required')}><Input id="cs-short" value={shortName} onChange={(e) => setShortName(e.target.value)} maxLength={100} /></Field>
        <Field htmlFor="cs-summary" label={t('summary')}><Textarea id="cs-summary" rows={4} value={summary} onChange={(e) => setSummary(e.target.value)} /></Field>
        <Field htmlFor="cs-category" label={t('category')}>
          <Select id="cs-category" value={category} onValueChange={setCategory} options={[{ value: ROOT, label: t('noCategory') }, ...categories.map((c) => ({ value: c.id, label: c.name }))]} />
        </Field>
        <Field htmlFor="cs-hours" label={t('hours')} help={t('hoursHelp')}><Input id="cs-hours" inputMode="decimal" value={hours} onChange={(e) => setHours(e.target.value)} maxLength={7} className="sm:max-w-40" /></Field>
        <PeriodSelect id="cs-period" value={period} onChange={setPeriod} />
        <div className="grid gap-7 sm:grid-cols-2">
          <Field htmlFor="cs-start" label={t('startAt')}><Input id="cs-start" type="datetime-local" value={startAt} onChange={(e) => setStartAt(e.target.value)} /></Field>
          <Field htmlFor="cs-end" label={t('endAt')}><Input id="cs-end" type="datetime-local" value={endAt} onChange={(e) => setEndAt(e.target.value)} /></Field>
        </div>
        <Checkbox id="cs-visible" checked={visible} onCheckedChange={setVisible} label={t('visible')} />
        <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
      </form>
      {canDelete ? (
        <Card className="sm:max-w-2xl">
          <CardHeader><h2 className="text-base font-semibold tracking-tight text-fg-primary">{t('dangerZone')}</h2></CardHeader>
          <CardContent className="grid gap-5">
            <p className="text-fg-muted">{t('deleteBody')}</p>
            <div><Button variant="danger" onClick={() => setConfirming(true)}>{t('delete')}</Button></div>
          </CardContent>
          <AlertDialog open={confirming} onOpenChange={setConfirming}>
            <AlertDialogContent title={t('deleteConfirm', { name: course.fullName })} description={t('deleteBody')} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger"
              onConfirm={remove} onError={(e) => toast({ title: periodError(e) ?? te('generic'), tone: 'danger' })} />
          </AlertDialog>
        </Card>
      ) : null}
    </div>
  );
}
