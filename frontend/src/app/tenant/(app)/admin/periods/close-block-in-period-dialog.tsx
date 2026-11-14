'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useId, useState, type FormEvent, type ReactNode } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, RadioGroup, Skeleton } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatPercent } from '@/lib/gradebook/format';
import { useCloseBlockInPeriod, useGradingTemplate } from '@/lib/gradebook/hooks';
import type { BlockedCourse, PeriodCloseResult } from '@/lib/gradebook/types';
import type { PeriodDto } from '@/lib/periods/types';

/** Errores de la acción con mensaje propio (`periods.closeBlock.errors.*`). */
const ERRORS = new Set(['COURSE_READ_ONLY', 'FORBIDDEN', 'NOT_FOUND', 'VALIDATION']);
/** Por qué no se cerró un curso, con mensaje propio; otro código del dominio va con el texto del libro (`gradebook.errors.*`). */
const REASONS = new Set(['GRADEBOOK_UNGRADED_SUBMISSIONS', 'GRADEBOOK_WEIGHTS_INCOMPLETE', 'GRADEBOOK_OPEN_ACTIVITIES', 'INTERNAL_ERROR']);
const GRADEBOOK_ERRORS = new Set(['COURSE_READ_ONLY', 'GRADEBOOK_BLOCK_CLOSED', 'GRADEBOOK_CONFLICT', 'GRADEBOOK_TEMPLATE_LOCKED', 'FORBIDDEN', 'NOT_FOUND']);

function ReportList({ title, help, children }: { title: string; help?: string; children: ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="grid gap-2">
      <h3 id={id} className="text-sm font-semibold text-fg-primary">{title}</h3>
      {help ? <p className="text-xs text-fg-muted">{help}</p> : null}
      <ul className="grid max-h-48 gap-2 overflow-y-auto text-sm text-fg-default">{children}</ul>
    </section>
  );
}

/**
 * «Cerrar un bloque en todos los cursos» de un periodo (`period:manage`; spec frente E §6): se elige un bloque de la plantilla de la
 * institución (el cierre lo empareja en cada curso por su identificador, no por su nombre) y el informe dice qué cursos se cerraron, cuáles
 * ya lo estaban, cuáles no tienen ese bloque y cuáles no se pudieron cerrar y por qué (entregas sin calificar con sus nombres y tareas,
 * porcentajes, actividades todavía abiertas, como cuestionarios, con su fecha, o un fallo inesperado de ese curso). Un periodo cerrado responde 409 COURSE_READ_ONLY.
 */
export function CloseBlockInPeriodDialog({ period, onClose }: { period: PeriodDto; onClose: () => void }) {
  const t = useTranslations('periods.closeBlock');
  const tg = useTranslations('gradebook');
  const tc = useTranslations('common');
  const format = useFormatter();
  const locale = useLocale();
  const template = useGradingTemplate();
  const close = useCloseBlockInPeriod();
  const [chosen, setChosen] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [report, setReport] = useState<PeriodCloseResult | null>(null);

  const blocks = (template.data?.nodes ?? []).filter((n) => n.kind === 'BLOCK' && n.id);
  const date = (iso: string) => format.dateTime(new Date(`${iso}T00:00:00Z`), { dateStyle: 'medium', timeZone: 'UTC' });
  const name = (id: string) => {
    const c = report?.courses.find((x) => x.id === id);
    return c ? `${c.fullName} (${c.shortName})` : id;
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!chosen) { setError(t('pick')); return; }
    setError(null);
    try {
      setReport(await close.mutateAsync({ periodId: period.id, templateBlockId: chosen }));
    } catch (err) {
      setError(isApiError(err) && ERRORS.has(err.code) ? t(`errors.${err.code}` as 'errors.generic') : t('errors.generic'));
    }
  };

  const reason = (b: BlockedCourse) => {
    if (REASONS.has(b.code)) return t(`reasons.${b.code}` as 'reasons.INTERNAL_ERROR');
    return t('reasons.other', { message: tg(GRADEBOOK_ERRORS.has(b.code) ? `errors.${b.code}` as 'errors.generic' : 'errors.generic') });
  };

  const body = report ? (
    <div className="grid gap-6">
      {report.courses.length === 0 ? <p className="text-sm text-fg-muted">{t('noCourses')}</p> : null}
      {report.closed.length > 0 ? <ReportList title={t('closed', { count: report.closed.length })}>{report.closed.map((id) => <li key={id}>{name(id)}</li>)}</ReportList> : null}
      {report.alreadyClosed.length > 0 ? (
        <ReportList title={t('alreadyClosed', { count: report.alreadyClosed.length })}>{report.alreadyClosed.map((id) => <li key={id}>{name(id)}</li>)}</ReportList>
      ) : null}
      {report.missingBlock.length > 0 ? (
        <ReportList title={t('missing', { count: report.missingBlock.length })} help={t('missingHelp')}>{report.missingBlock.map((id) => <li key={id}>{name(id)}</li>)}</ReportList>
      ) : null}
      {report.blocked.length > 0 ? (
        <ReportList title={t('blocked', { count: report.blocked.length })}>
          {report.blocked.map((b) => (
            <li key={b.courseId} className="grid gap-1 rounded-md border border-border-subtle p-4">
              <span className="font-medium text-fg-primary">{name(b.courseId)}</span>
              <span className="text-fg-default">{reason(b)}</span>
              {b.ungraded.length > 0 ? (
                <ul className="ml-5 list-disc text-fg-muted">{b.ungraded.map((u) => <li key={`${u.userId}:${u.activityItemId}`}>{u.name} — {u.title}</li>)}</ul>
              ) : null}
              {b.weights.length > 0 ? (
                <ul className="ml-5 list-disc text-fg-muted">{b.weights.map((w) => <li key={w.categoryId}>{w.sum === null ? w.name : `${w.name}: ${formatPercent(w.sum, locale)}`}</li>)}</ul>
              ) : null}
              {b.open.length > 0 ? (
                <ul className="ml-5 list-disc text-fg-muted">
                  {b.open.map((a) => <li key={a.activityItemId}>{tg('openUntil', { title: a.title, date: format.dateTime(new Date(a.until), { dateStyle: 'long', timeStyle: 'short' }) })}</li>)}
                </ul>
              ) : null}
            </li>
          ))}
        </ReportList>
      ) : null}
    </div>
  ) : template.isPending ? <div className="grid gap-4" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-16" /></div>
    : template.isError ? <Alert tone="danger">{t('templateFailed')}</Alert>
      : blocks.length === 0 ? <Alert tone="info">{t('noBlocks')}</Alert> : (
        <fieldset className="grid gap-4">
          <legend className="mb-3 text-sm font-medium text-fg-default">{t('block')}</legend>
          <RadioGroup value={chosen} onValueChange={(v) => { setChosen(v); setError(null); }}
            options={blocks.map((b) => ({
              value: b.id!, label: b.name,
              description: [b.startsOn && b.endsOn ? `${date(b.startsOn)} – ${date(b.endsOn)}` : null, t('blockId', { id: b.id! })].filter(Boolean).join(' · '),
            }))} />
        </fieldset>
      );

  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('title')} description={t('body', { name: period.name })} closeLabel={tc('close')} size="lg">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {body}
          <DialogFooter className="mt-0">
            {report ? <Button onClick={onClose}>{tc('close')}</Button> : (
              <>
                <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
                <Button type="submit" variant="danger" loading={close.isPending} disabled={!chosen || blocks.length === 0}>{t('confirm')}</Button>
              </>
            )}
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
