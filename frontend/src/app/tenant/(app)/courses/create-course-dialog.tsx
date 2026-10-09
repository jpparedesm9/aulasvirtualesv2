'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, Select, Textarea, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { CategoryDto, CourseDto } from '@/lib/api/types';
import { toIsoOrNull } from '@/lib/utils/datetime';

const NONE = '__none';

export function CreateCourseDialog({ open, onOpenChange, categories }: { open: boolean; onOpenChange: (o: boolean) => void; categories: CategoryDto[] }) {
  const t = useTranslations('courses');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const ta = useTranslations('auth');
  const { toast } = useToast();
  const qc = useQueryClient();
  const navigate = useNavigate();
  const [shortName, setShortName] = useState('');
  const [fullName, setFullName] = useState('');
  const [summary, setSummary] = useState('');
  const [category, setCategory] = useState(NONE);
  const [visible, setVisible] = useState(true);
  const [startAt, setStartAt] = useState('');
  const [endAt, setEndAt] = useState('');
  const [errors, setErrors] = useState<{ shortName?: string; fullName?: string; dates?: string }>({});
  const [formError, setFormError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    const next: typeof errors = {};
    if (!shortName.trim()) next.shortName = ta('fieldRequired');
    if (!fullName.trim()) next.fullName = ta('fieldRequired');
    const start = toIsoOrNull(startAt);
    const end = toIsoOrNull(endAt);
    if (start && end && end <= start) next.dates = t('datesInvalid');
    setErrors(next);
    if (Object.keys(next).length) return;
    setPending(true); setFormError(null);
    try {
      const created = await api.post<CourseDto>('tenant/courses', {
        shortName: shortName.trim(), fullName: fullName.trim(), summary, visible, startAt: start, endAt: end, categoryId: category === NONE ? null : category,
      });
      await qc.invalidateQueries({ queryKey: ['courses'] });
      toast({ title: t('created'), tone: 'success' });
      onOpenChange(false);
      navigate.push(`/courses/${created.id}`);
    } catch (e) {
      setFormError(isApiError(e) && e.code === 'CONFLICT' ? t('duplicate') : te('generic'));
    } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('create')} description={t('createBody')} closeLabel={tc('close')} className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <form onSubmit={submit} noValidate className="grid gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="cc-short" label={t('shortName')} help={t('shortNameHelp')} error={errors.shortName} required requiredLabel={tc('required')}>
            <Input id="cc-short" value={shortName} onChange={(e) => setShortName(e.target.value)} autoComplete="off" maxLength={100} />
          </Field>
          <Field htmlFor="cc-full" label={t('fullName')} error={errors.fullName} required requiredLabel={tc('required')}>
            <Input id="cc-full" value={fullName} onChange={(e) => setFullName(e.target.value)} autoComplete="off" maxLength={255} />
          </Field>
          <Field htmlFor="cc-summary" label={t('summary')}>
            <Textarea id="cc-summary" value={summary} onChange={(e) => setSummary(e.target.value)} rows={3} />
          </Field>
          {categories.length > 0 ? (
            <Field htmlFor="cc-category" label={t('category')}>
              <Select id="cc-category" value={category} onValueChange={setCategory} options={[{ value: NONE, label: t('noCategory') }, ...categories.map((c) => ({ value: c.id, label: c.name }))]} />
            </Field>
          ) : null}
          <div className="grid gap-7 sm:grid-cols-2">
            <Field htmlFor="cc-start" label={t('startAt')}><Input id="cc-start" type="datetime-local" value={startAt} onChange={(e) => setStartAt(e.target.value)} /></Field>
            <Field htmlFor="cc-end" label={t('endAt')} error={errors.dates}><Input id="cc-end" type="datetime-local" value={endAt} onChange={(e) => setEndAt(e.target.value)} /></Field>
          </div>
          <Checkbox id="cc-visible" label={t('visible')} checked={visible} onCheckedChange={setVisible} />
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending}>{tc('create')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
