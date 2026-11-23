'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { PeriodSelect } from '@/components/app/period-select';
import { Alert, Button, Checkbox, Field, Input, Select, Sheet, SheetContent, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { CategoryDto, CourseDto } from '@/lib/api/types';
import { periodChange } from '@/lib/courses/period-change';
import { periodErrorMessage } from '@/lib/periods/errors';

/** "No category" value of the category select. */
const ROOT = '__root';

/**
 * Function: EditCourseSheet
 *
 * Side panel to edit the basics of a course from the admin table: full name, code, category, period and visibility. Saves with one PATCH and,
 * when the category changed, a move; then refreshes every `courses` query. The form state starts from `course` only once, so give it a
 * new `key` on every opening (course id plus an opening counter) to drop a discarded draft or an old error.
 *
 * Parameters:
 *
 *    course       - Course being edited.
 *    categories   - Category tree, for the category select.
 *    canCreate    - Whether the user has `course:create`, which moving a course needs; without it the category is shown but locked.
 *    open         - Whether the panel is open.
 *    onOpenChange - Called with the new open state (false after saving or dismissing).
 */
export function EditCourseSheet({ course, categories, canCreate, open, onOpenChange }: { course: CourseDto; categories: CategoryDto[]; canCreate: boolean; open: boolean; onOpenChange: (open: boolean) => void }) {
  const t = useTranslations('courses');
  const ta = useTranslations('coursesAdmin');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const tp = useTranslations('periods.errors');
  const tauth = useTranslations('auth');
  const { toast } = useToast();
  const qc = useQueryClient();
  const [fullName, setFullName] = useState(course.fullName);
  const [shortName, setShortName] = useState(course.shortName);
  const [category, setCategory] = useState(course.categoryId ?? ROOT);
  const [period, setPeriod] = useState(course.periodId ?? '');
  const [visible, setVisible] = useState(course.visible);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!fullName.trim() || !shortName.trim()) { setError(tauth('fieldRequired')); return; }
    setPending(true); setError(null);
    let patched = false;
    try {
      await api.patch(`tenant/courses/${course.id}`, { fullName: fullName.trim(), shortName: shortName.trim(), visible, ...periodChange(course.periodId, period) });
      patched = true;
      if (canCreate && category !== (course.categoryId ?? ROOT)) await api.post(`tenant/courses/${course.id}/move`, { categoryId: category === ROOT ? null : category });
      await qc.invalidateQueries({ queryKey: ['courses'] });
      toast({ title: t('saved'), tone: 'success' });
      onOpenChange(false);
    } catch (e) {
      // The PATCH may have gone through before the move failed: the table must not keep showing the old values.
      if (patched) void qc.invalidateQueries({ queryKey: ['courses'] });
      // 409s: duplicate code, a closed period picked, or the course's own period closed while the panel was open.
      const closed = isApiError(e) && (e.code === 'PERIOD_CLOSED' || e.code === 'COURSE_READ_ONLY') ? periodErrorMessage(e, tp, te('generic')) : null;
      setError(isApiError(e) && e.code === 'CONFLICT' ? t('duplicate') : closed ?? te('generic'));
    } finally { setPending(false); }
  };

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent side="right" title={ta('editTitle')} closeLabel={tc('close')} className="sm:w-[min(28rem,calc(100%-3rem))]">
        <form onSubmit={submit} noValidate className="grid gap-7 px-6 pb-6">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="ec-full" label={t('fullName')} required requiredLabel={tc('required')}><Input id="ec-full" value={fullName} onChange={(e) => setFullName(e.target.value)} maxLength={255} /></Field>
          <Field htmlFor="ec-short" label={t('shortName')} help={t('shortNameHelp')} required requiredLabel={tc('required')}><Input id="ec-short" value={shortName} onChange={(e) => setShortName(e.target.value)} maxLength={100} /></Field>
          <Field htmlFor="ec-category" label={t('category')} help={canCreate ? undefined : ta('categoryLocked')}>
            <Select id="ec-category" disabled={!canCreate} value={category} onValueChange={setCategory} options={[{ value: ROOT, label: t('noCategory') }, ...categories.map((c) => ({ value: c.id, label: c.name }))]} />
          </Field>
          <PeriodSelect id="ec-period" value={period} onChange={setPeriod} />
          <Checkbox id="ec-visible" checked={visible} onCheckedChange={setVisible} label={t('visible')} />
          <div className="flex gap-4">
            <Button type="submit" loading={pending}>{tc('save')}</Button>
            <Button type="button" variant="secondary" disabled={pending} onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
          </div>
        </form>
      </SheetContent>
    </Sheet>
  );
}
