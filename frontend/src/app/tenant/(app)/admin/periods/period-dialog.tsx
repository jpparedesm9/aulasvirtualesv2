'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { periodErrorMessage } from '@/lib/periods/errors';
import { useCreatePeriod, useUpdatePeriod } from '@/lib/periods/hooks';
import type { PeriodDto, UpdatePeriodInput } from '@/lib/periods/types';

/** Crea (`period` null) o edita un periodo. Las fechas son opcionales; vaciarlas se hace con `clearDates` (una sola, en dos llamadas). */
export function PeriodDialog({ open, onOpenChange, period }: { open: boolean; onOpenChange: (o: boolean) => void; period: PeriodDto | null }) {
  const t = useTranslations('periods');
  const te = useTranslations('periods.errors');
  const tc = useTranslations('common');
  const ta = useTranslations('auth');
  const { toast } = useToast();
  const create = useCreatePeriod();
  const update = useUpdatePeriod();
  const [name, setName] = useState(period?.name ?? '');
  const [code, setCode] = useState(period?.code ?? '');
  const [startsOn, setStartsOn] = useState(period?.startsOn ?? '');
  const [endsOn, setEndsOn] = useState(period?.endsOn ?? '');
  const [nameError, setNameError] = useState<string | null>(null);
  const [endError, setEndError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const pending = create.isPending || update.isPending;

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    setError(null); setNameError(null); setEndError(null);
    if (!name.trim()) { setNameError(ta('fieldRequired')); return; }
    if (startsOn && endsOn && endsOn < startsOn) { setEndError(t('endBeforeStart')); return; }
    const trimmedCode = code.trim();
    try {
      if (period) {
        const emptied = !startsOn && !endsOn && !!(period.startsOn || period.endsOn);
        // El servidor trata null como «sin cambio» y `clearDates` borra las dos fechas (ignorando las que lleguen con él):
        // vaciar solo una exige borrar las dos y volver a poner la que queda.
        const clearedOne = !emptied && ((!!period.startsOn && !startsOn) || (!!period.endsOn && !endsOn));
        const base = { name: name.trim(), code: trimmedCode };   // «» vacía el código
        if (emptied || clearedOne) await update.mutateAsync({ id: period.id, input: { ...base, clearDates: true } });
        if (!emptied) {
          const dates: UpdatePeriodInput = { ...(startsOn ? { startsOn } : {}), ...(endsOn ? { endsOn } : {}) };
          await update.mutateAsync({ id: period.id, input: clearedOne ? dates : { ...base, ...dates } });
        }
      } else {
        await create.mutateAsync({ name: name.trim(), ...(trimmedCode ? { code: trimmedCode } : {}), ...(startsOn ? { startsOn } : {}), ...(endsOn ? { endsOn } : {}) });
      }
      toast({ title: period ? t('saved') : t('created'), tone: 'success' });
      onOpenChange(false);
    } catch (e) {
      if (isApiError(e) && e.code === 'PERIOD_NAME_TAKEN') setNameError(te('PERIOD_NAME_TAKEN'));
      else setError(periodErrorMessage(e, te, te('generic')));
    }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={period ? period.name : t('create')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="pe-name" label={t('name')} error={nameError} required requiredLabel={tc('required')}><Input id="pe-name" value={name} onChange={(e) => setName(e.target.value)} maxLength={120} autoComplete="off" /></Field>
          <Field htmlFor="pe-code" label={t('code')} help={t('codeHelp')}><Input id="pe-code" value={code} onChange={(e) => setCode(e.target.value)} maxLength={50} autoComplete="off" /></Field>
          <div className="grid gap-7 sm:grid-cols-2">
            <Field htmlFor="pe-start" label={t('startsOn')}><Input id="pe-start" type="date" value={startsOn} onChange={(e) => setStartsOn(e.target.value)} /></Field>
            <Field htmlFor="pe-end" label={t('endsOn')} error={endError}><Input id="pe-end" type="date" value={endsOn} onChange={(e) => setEndsOn(e.target.value)} /></Field>
          </div>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending}>{period ? tc('save') : tc('create')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
