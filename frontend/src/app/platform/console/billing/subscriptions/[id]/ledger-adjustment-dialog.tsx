'use client';
import { useTranslations } from 'next-intl';
import * as z from 'zod/mini';
import { Alert, Button, DialogContent, DialogFooter, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import { parseUsdToCents } from '@/lib/billing/money';
import type { LedgerAdjustmentResult } from '@/lib/platform-billing/api';
import { useAdjustLedger } from '@/lib/platform-billing/hooks';

const MAX_CENTS = 10_000_000;
const schema = z.object({
  amount: z.string().check(z.trim(), z.refine((v) => { const c = parseUsdToCents(v); return c !== null && c !== 0 && Math.abs(c) <= MAX_CENTS; }, 'amountInvalid')),
  note: z.string().check(z.trim(), z.minLength(1, 'noteRequired'), z.maxLength(500, 'noteRejected'), z.refine((v) => !/[\p{Cc}\p{Zl}\p{Zp}\u202A-\u202E\u2066-\u2069]/u.test(v), 'noteRejected')),
});

/** Ajuste manual con signo del libro mayor de una institución (spec C): el importe se escribe en dólares y viaja en centavos enteros. */
export function LedgerAdjustmentDialog({ tenantId, tenantName, onClose, onAdjusted }: {
  tenantId: string; tenantName: string; onClose: () => void; onAdjusted: (r: LedgerAdjustmentResult) => void;
}) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const adjust = useAdjustLedger(tenantId);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'), defaultValues: { amount: '', note: '' },
    mutate: async (v) => {
      const amountCents = parseUsdToCents(v.amount);
      if (amountCents === null) return;
      try {
        onAdjusted(await adjust.mutateAsync({ amountCents, note: v.note }));
      } catch (e) {
        if (isApiError(e) && e.status === 404) throw new Error(t('errTenantGone'));
        // El servidor solo admite una línea sin caracteres de control: el rechazo se muestra en el campo, no como error genérico.
        if (isApiError(e) && e.status === 422 && e.problem?.field === 'note') throw new ApiError(e.status, e.code, t('errLedgerNoteRejected'), { note: 'noteRejected' }, e.problem);
        throw e;
      }
    },
    onSuccess: () => { toast({ title: t('ledgerAdjusted'), tone: 'success' }); onClose(); },
  });
  const { register, formState: { errors } } = form;
  return (
    <DialogContent title={t('ledgerAdjustTitle', { name: tenantName })} description={t('ledgerAdjustBody')} closeLabel={tc('close')}>
      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="la-amount" label={t('ledgerAmount')} help={t('ledgerAmountHelp')} error={errors.amount?.message ? t('errLedgerAmount') : undefined} required requiredLabel={tc('required')}>
          <Input id="la-amount" inputMode="decimal" autoComplete="off" {...register('amount')} />
        </Field>
        <Field htmlFor="la-note" label={t('ledgerNote')} help={t('ledgerNoteHelp')} error={errors.note?.message ? t(errors.note.message === 'noteRequired' ? 'errLedgerNote' : 'errLedgerNoteRejected') : undefined} required requiredLabel={tc('required')}>
          <Input id="la-note" maxLength={500} autoComplete="off" {...register('note')} />
        </Field>
        <DialogFooter className="mt-0">
          <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending}>{t('ledgerSubmit')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}
