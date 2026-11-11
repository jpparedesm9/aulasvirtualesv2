'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, Textarea, useToast } from '@/components/ui';
import { PeriodSelect } from '@/components/app/period-select';
import { api } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { CohortDto } from '@/lib/api/types';
import { periodErrorMessage } from '@/lib/periods/errors';

export function CohortDialog({ open, onOpenChange, cohort }: { open: boolean; onOpenChange: (o: boolean) => void; cohort: CohortDto | null }) {
  const t = useTranslations('cohorts');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const tp = useTranslations('periods.errors');
  const ta = useTranslations('auth');
  const { toast } = useToast();
  const qc = useQueryClient();
  const router = useRouter();
  const navigate = useNavigate();
  const [name, setName] = useState(cohort?.name ?? '');
  const [idNumber, setIdNumber] = useState(cohort?.idNumber ?? '');
  const [description, setDescription] = useState(cohort?.description ?? '');
  const [period, setPeriod] = useState(cohort?.periodId ?? '');
  const [nameError, setNameError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!name.trim()) { setNameError(ta('fieldRequired')); return; }
    setNameError(null); setPending(true); setError(null);
    try {
      // El periodo solo viaja si cambió; quitarlo es `clearPeriod` (gana sobre `periodId`).
      const current = cohort?.periodId ?? '';
      const body = { name: name.trim(), idNumber, description, ...(period === current ? {} : period ? { periodId: period } : { clearPeriod: true }) };
      if (cohort) await api.patch(`tenant/cohorts/${cohort.id}`, body);
      else { const created = await api.post<CohortDto>('tenant/cohorts', body); navigate.push(`/admin/cohorts/${created.id}`); }
      await qc.invalidateQueries({ queryKey: ['cohorts'] });
      toast({ title: cohort ? t('saved') : t('created'), tone: 'success' });
      onOpenChange(false);
      router.refresh();
    } catch (e) {
      setError(isApiError(e) && e.code === 'CONFLICT' ? t('duplicate') : isApiError(e) && e.code === 'PERIOD_CLOSED' ? periodErrorMessage(e, tp, te('generic')) : te('generic'));
    } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={cohort ? cohort.name : t('create')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="co-name" label={t('name')} error={nameError} required requiredLabel={tc('required')}><Input id="co-name" value={name} onChange={(e) => setName(e.target.value)} maxLength={200} autoComplete="off" /></Field>
          <Field htmlFor="co-id" label={t('idNumber')} help={t('idNumberHelp')}><Input id="co-id" value={idNumber} onChange={(e) => setIdNumber(e.target.value)} maxLength={100} autoComplete="off" /></Field>
          <Field htmlFor="co-desc" label={t('descriptionLabel')}><Textarea id="co-desc" rows={3} value={description} onChange={(e) => setDescription(e.target.value)} /></Field>
          <PeriodSelect id="co-period" value={period} onChange={setPeriod} allowClosed />
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending}>{cohort ? tc('save') : tc('create')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
