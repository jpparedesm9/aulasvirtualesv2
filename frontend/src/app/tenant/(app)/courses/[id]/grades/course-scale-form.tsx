'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Alert, Button, Field, Input, useToast } from '@/components/ui';
import { inputClassName } from '@/components/ui/input';
import { isApiError } from '@/lib/api/problem';
import { errorKey, isConflict, problemsByField } from '@/lib/gradebook/errors';
import { formatDecimal, formatPoints, parseDecimal } from '@/lib/gradebook/format';
import { useCourseSettings, useSaveCourseSettings } from '@/lib/gradebook/hooks';
import type { CourseSettings } from '@/lib/gradebook/types';
import { cn } from '@/lib/utils/cn';

/** Nota mínima por defecto de una escala (como `GradingScheme.defaultPassing`): 7 sobre 10, 70 sobre 100. */
const defaultPassing = (scale: number) => (scale === 100 ? 70 : 7);

/**
 * «Escala y nota mínima del curso» (Ruling 39): solo si la institución deja que cada curso las cambie. Vacías, el curso hereda; se
 * muestra lo que se heredaría y lo que rige. Se mandan siempre las dos (`null` = hereda), con la versión de la raíz del libro.
 */
export function CourseScaleForm({ courseId, canManage }: { courseId: string; canManage: boolean }) {
  const query = useCourseSettings(courseId);
  if (!query.data || !query.data.courseMayOverride) return null;
  return <ScaleForm key={query.data.version} courseId={courseId} data={query.data} canManage={canManage} onRefetch={() => void query.refetch()} />;
}

function ScaleForm({ courseId, data, canManage, onRefetch }: { courseId: string; data: CourseSettings; canManage: boolean; onRefetch: () => void }) {
  const t = useTranslations('gradebook.structure.scale');
  const tg = useTranslations('gradebook');
  const locale = useLocale();
  const { toast } = useToast();
  const uid = useId();
  const save = useSaveCourseSettings(courseId);
  const [scale, setScale] = useState(data.scale === null ? '' : String(data.scale));
  const [passing, setPassing] = useState(data.passing === null ? '' : formatDecimal(data.passing, locale));
  const [errors, setErrors] = useState<{ scale?: string; passing?: string }>({});
  const [error, setError] = useState<string | null>(null);

  const chosenScale = scale === '' ? data.institutionScale : Number(scale);
  const inheritedHelp = chosenScale === data.institutionScale
    ? t('passingInherit', { passing: formatPoints(data.institutionPassing, locale) })
    : t('passingDefault', { passing: formatPoints(defaultPassing(chosenScale), locale), scale: chosenScale });
  const range = t('passingRange', { max: chosenScale });

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    const parsed = parseDecimal(passing, { min: 0, max: chosenScale, minExclusive: true });
    if (parsed.kind === 'error') { setErrors({ passing: range }); return; }
    setErrors({});
    try {
      await save.mutateAsync({ scale: scale === '' ? null : Number(scale), passing: parsed.kind === 'value' ? parsed.cents / 100 : null, version: data.version });
      toast({ title: t('saved'), tone: 'success' });
    } catch (err) {
      if (isConflict(err)) { setError(t('conflict')); onRefetch(); return; }
      if (isApiError(err) && err.code === 'GRADEBOOK_OVERRIDE_FORBIDDEN') { setError(tg('errors.GRADEBOOK_OVERRIDE_FORBIDDEN')); onRefetch(); return; }
      const byField = problemsByField(err);
      const mine = {
        scale: byField.scale ? t('scaleInvalid') : undefined,
        passing: byField.passing ? (byField.passing.reason === 'out_of_scale' ? t('outOfScale') : range) : undefined,
      };
      if (mine.scale || mine.passing) setErrors(mine);
      else setError(tg(errorKey(err) as 'errors.generic'));
    }
  };

  const id = (f: string) => `${uid}-${f}`;
  return (
    <section aria-labelledby={id('title')} className="grid gap-6 rounded-lg border border-border-subtle p-7">
      <div className="grid gap-2">
        <h3 id={id('title')} className="text-base font-semibold text-fg-primary">{t('title')}</h3>
        <p className="text-sm text-fg-muted">{t('effective', { scale: data.effectiveScale, passing: formatPoints(data.effectivePassing, locale) })}</p>
      </div>
      <form onSubmit={submit} noValidate className="grid gap-6">
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <div className="grid gap-6 sm:grid-cols-2">
          <Field htmlFor={id('scale')} label={t('scale')} error={errors.scale}>
            <select id={id('scale')} value={scale} disabled={!canManage} className={cn(inputClassName, 'pr-5')} onChange={(e) => { setScale(e.target.value); setErrors({}); }}>
              <option value="">{t('inherit', { scale: data.institutionScale })}</option>
              <option value="10">{t('over', { scale: 10 })}</option>
              <option value="100">{t('over', { scale: 100 })}</option>
            </select>
          </Field>
          <Field htmlFor={id('passing')} label={t('passing')} help={inheritedHelp} error={errors.passing}>
            <Input id={id('passing')} inputMode="decimal" autoComplete="off" value={passing} disabled={!canManage} invalid={!!errors.passing}
              onChange={(e) => { setPassing(e.target.value); setErrors({}); }} />
          </Field>
        </div>
        {canManage ? <div><Button type="submit" variant="secondary" loading={save.isPending}>{t('save')}</Button></div> : null}
      </form>
    </section>
  );
}
