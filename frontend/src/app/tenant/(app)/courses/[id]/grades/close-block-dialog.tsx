'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useId, useState, type FormEvent, type ReactNode } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Skeleton, Textarea, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { errorKey, fieldProblems, problemOf } from '@/lib/gradebook/errors';
import { formatPercent } from '@/lib/gradebook/format';
import { useCloseCategory, useClosePreview, useGradebookStructure, useReopenCategory } from '@/lib/gradebook/hooks';
import type { GridCategory, OpenActivity, StructureCategory, Ungraded, WeightProblem } from '@/lib/gradebook/types';
import { MAX_REASON } from './exempt-dialog';

/** La versión de una categoría en la estructura (la raíz si `id` es nulo): cerrar y reabrir la mandan siempre (Ruling 15). */
function versionOf(node: StructureCategory | undefined, id: string | null): number | undefined {
  if (!node) return undefined;
  if (id === null || node.id === id) return node.version;
  for (const child of node.categories ?? []) {
    const v = versionOf(child, id);
    if (v !== undefined) return v;
  }
  return undefined;
}

function NamedList({ title, children }: { title: string; children: ReactNode }) {
  const id = useId();
  return (
    <section className="grid gap-3">
      <h3 id={id} className="text-sm font-semibold text-fg-primary">{title}</h3>
      <ul aria-labelledby={id} className="grid max-h-40 gap-2 overflow-y-auto text-sm text-fg-default">{children}</ul>
    </section>
  );
}

/**
 * Cerrar un bloque (o, con `category` nulo, las notas de todo el curso) con su vista previa: cuántas notas se guardan, las celdas que
 * contarán 0, y lo que impide cerrar (entregas sin calificar, porcentajes que no suman 100, actividades todavía abiertas como un
 * cuestionario antes de su cierre, con su fecha). Si el servidor rechaza el cierre (409) se muestran sus listas. Reabrir exige un motivo (1..500). Los dos mandan la versión de la categoría y esperan a tenerla; si otra persona la cambió
 * (409) se vuelve a leer la estructura (y la vista previa) y el siguiente intento va sobre la versión nueva.
 */
export function CloseBlockDialog({ courseId, category, mode, open, onOpenChange, onDone }: {
  courseId: string; category: Pick<GridCategory, 'id' | 'name'> | null; mode: 'close' | 'reopen'; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void;
}) {
  const t = useTranslations('gradebook');
  const tc = useTranslations('common');
  const locale = useLocale();
  const format = useFormatter();
  const { toast } = useToast();
  const categoryId = category?.id ?? null;
  const closing = mode === 'close';
  const preview = useClosePreview(courseId, categoryId, { enabled: closing });
  const structure = useGradebookStructure(courseId);
  const close = useCloseCategory(courseId);
  const reopen = useReopenCategory(courseId);
  const [reason, setReason] = useState('');
  const [invalid, setInvalid] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [refused, setRefused] = useState<{ ungraded: Ungraded[]; weights: WeightProblem[]; open: OpenActivity[] } | null>(null);

  const title = category ? t(closing ? 'closeNamed' : 'reopenNamed', { name: category.name }) : t(closing ? 'closeCourseTitle' : 'reopenCourseTitle');
  const version = versionOf(structure.data?.root, categoryId);
  const ungraded = refused?.ungraded ?? preview.data?.ungraded ?? [];
  const weights = refused?.weights ?? preview.data?.weights ?? [];
  const stillOpen = refused?.open ?? preview.data?.open ?? [];
  const blocked = ungraded.length > 0 || weights.length > 0 || stillOpen.length > 0;

  const finish = (msg: string) => { toast({ title: msg, tone: 'success' }); onDone(); onOpenChange(false); };
  /** Otra persona cambió la categoría: se relee su versión (y lo que impide cerrar) para el siguiente intento. */
  const conflicted = async (err: unknown) => {
    if (!isApiError(err) || err.code !== 'GRADEBOOK_CONFLICT') return false;
    setRefused(null);
    setError(category ? t('blockConflict', { name: category.name }) : t('courseConflict'));
    await Promise.all([structure.refetch(), closing ? preview.refetch() : null]);
    return true;
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (version === undefined) return;               // nunca sin versión (Ruling 15)
    setError(null);
    if (closing) {
      try {
        await close.mutateAsync({ categoryId, version });
        finish(category ? t('closedDone', { name: category.name }) : t('closedCourseDone'));
      } catch (err) {
        if (await conflicted(err)) return;
        const p = problemOf(err);
        const lists = { ungraded: (p?.ungraded as Ungraded[] | undefined) ?? [], weights: (p?.weights as WeightProblem[] | undefined) ?? [], open: (p?.open as OpenActivity[] | undefined) ?? [] };
        if (lists.ungraded.length > 0 || lists.weights.length > 0 || lists.open.length > 0) setRefused(lists);
        else setError(t(errorKey(err) as 'errors.generic'));
      }
      return;
    }
    const text = reason.trim();
    if (text.length === 0) { setInvalid(t('reasonRequired')); return; }
    if ([...text].length > MAX_REASON) { setInvalid(t('reasonTooLong', { max: MAX_REASON })); return; }
    try {
      await reopen.mutateAsync({ categoryId, reason: text, version });
      finish(category ? t('reopenedDone', { name: category.name }) : t('reopenedCourseDone'));
    } catch (err) {
      if (await conflicted(err)) return;
      const field = fieldProblems(err).find((p) => p.field === 'reason');
      if (field) setInvalid(field.reason === 'too_long' ? t('reasonTooLong', { max: MAX_REASON }) : t('reasonRequired'));
      else setError(t(errorKey(err) as 'errors.generic'));
    }
  };

  const weightText = (w: WeightProblem) => (w.sum === null ? w.name : `${w.name}: ${formatPercent(w.sum, locale)}`);
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={title} description={closing ? t('closeBody') : t('reopenBody')} closeLabel={tc('close')} size="lg">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {structure.isError ? <Alert tone="danger">{t(errorKey(structure.error) as 'errors.generic')}</Alert> : null}
          {closing ? (
            preview.isPending ? <div className="grid gap-4" aria-hidden><Skeleton className="h-6 w-64" /><Skeleton className="h-20" /></div>
              : preview.isError ? <Alert tone="danger">{t(errorKey(preview.error) as 'errors.generic')}</Alert> : (
                <div className="grid gap-6">
                  <p className="text-sm text-fg-default">{t('closeStudents', { count: preview.data.students })}</p>
                  {refused ? <Alert tone="danger">{t('closeRefused')}</Alert> : null}
                  {ungraded.length > 0 ? (
                    <NamedList title={t('ungradedList')}>{ungraded.map((u) => <li key={`${u.userId}:${u.activityItemId}`}>{u.name} — {u.title}</li>)}</NamedList>
                  ) : null}
                  {weights.length > 0 ? (
                    <NamedList title={t('weightsList')}>{weights.map((w) => <li key={w.categoryId}>{weightText(w)}</li>)}</NamedList>
                  ) : null}
                  {stillOpen.length > 0 ? (
                    <NamedList title={t('openList')}>
                      {stillOpen.map((a) => <li key={a.activityItemId}>{t('openUntil', { title: a.title, date: format.dateTime(new Date(a.until), { dateStyle: 'long', timeStyle: 'short' }) })}</li>)}
                    </NamedList>
                  ) : null}
                  {preview.data.unweighted.map((w) => <Alert key={w.categoryId} tone="info">{t('warnings.unweighted', { name: w.name })}</Alert>)}
                  {preview.data.zeroCells.length > 0 ? (
                    <NamedList title={t('zeroList')}>{preview.data.zeroCells.map((z) => <li key={`${z.userId}:${z.ref}`}>{z.name} — {z.item}</li>)}</NamedList>
                  ) : null}
                </div>
              )
          ) : (
            <Field htmlFor="gb-reopen-reason" label={t('reason')} error={invalid} help={t('reasonHelp', { max: MAX_REASON })}>
              <Textarea id="gb-reopen-reason" rows={3} maxLength={MAX_REASON} value={reason} invalid={!!invalid} onChange={(e) => { setReason(e.target.value); setInvalid(null); }} />
            </Field>
          )}
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            {closing ? (
              <Button type="submit" loading={close.isPending} disabled={preview.isPending || preview.isError || blocked || version === undefined}>{category ? t('closeBlock') : t('closeCourse')}</Button>
            ) : (
              <Button type="submit" loading={reopen.isPending} disabled={version === undefined}>{t('reopen')}</Button>
            )}
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
