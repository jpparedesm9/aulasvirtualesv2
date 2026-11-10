'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useLocale, useTranslations } from 'next-intl';
import { useMemo } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, Field, Input, PasswordInput, RadioGroup, Select, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { usdToCents } from '@/lib/platform-billing/format';
import { useRequestWithdrawal } from '@/lib/withdrawals/hooks';
import { withdrawalSummaryKey } from '@/lib/withdrawals/keys';
import { splitWithdrawal } from '@/lib/withdrawals/math';
import type { BankAccountType, WithdrawalMethod, WithdrawalRequestBody, WithdrawalSummary } from '@/lib/withdrawals/types';

const EMAIL_RE = /^[^\s@<>]+@[^\s@<>]+\.[A-Za-z]{2,}$/;
const ERR = {
  amountInvalid: 'errAmount', emailInvalid: 'errEmail', required: 'errRequired', countryInvalid: 'errCountry', accountInvalid: 'errAccount',
  documentInvalid: 'errDocument',
} as const;
const clean = (account: string) => account.replace(/[\s-]/g, '');

/** Mismas reglas que `Destinations` del backend; el mínimo y el saldo vienen del resumen. */
function schemaFor(minCents: number, availableCents: number) {
  return z.object({
    amount: z.string().check(z.trim()),
    method: z.enum(['PAYPAL', 'BANK']),
    paypalEmail: z.string().check(z.trim(), z.maxLength(254)),
    holderName: z.string().check(z.trim(), z.maxLength(120)),
    bankName: z.string().check(z.trim(), z.maxLength(120)),
    country: z.string().check(z.trim(), z.maxLength(2)),
    accountType: z.enum(['CHECKING', 'SAVINGS']),
    accountNumber: z.string().check(z.trim(), z.maxLength(64)),
    documentId: z.string().check(z.trim(), z.maxLength(40)),
  }).check(
    z.refine((v) => usdToCents(v.amount) !== null, { path: ['amount'], error: 'amountInvalid' }),
    z.refine((v) => { const c = usdToCents(v.amount); return c === null || c >= minCents; }, { path: ['amount'], error: 'belowMin' }),
    z.refine((v) => { const c = usdToCents(v.amount); return c === null || c <= availableCents; }, { path: ['amount'], error: 'aboveAvailable' }),
    z.refine((v) => v.method !== 'PAYPAL' || EMAIL_RE.test(v.paypalEmail), { path: ['paypalEmail'], error: 'emailInvalid' }),
    z.refine((v) => v.method !== 'BANK' || v.holderName.length >= 2, { path: ['holderName'], error: 'required' }),
    z.refine((v) => v.method !== 'BANK' || v.bankName.length >= 2, { path: ['bankName'], error: 'required' }),
    z.refine((v) => v.method !== 'BANK' || /^[A-Za-z]{2}$/.test(v.country), { path: ['country'], error: 'countryInvalid' }),
    z.refine((v) => v.method !== 'BANK' || /^[A-Za-z0-9]{4,34}$/.test(clean(v.accountNumber)), { path: ['accountNumber'], error: 'accountInvalid' }),
    z.refine((v) => v.method !== 'BANK' || /^[A-Za-z0-9.-]{3,40}$/.test(v.documentId), { path: ['documentId'], error: 'documentInvalid' }),
  );
}

const DEFAULTS = {
  amount: '', method: 'PAYPAL' as WithdrawalMethod, paypalEmail: '', holderName: '', bankName: '', country: '',
  accountType: 'SAVINGS' as BankAccountType, accountNumber: '', documentId: '',
};
const BANK_FIELDS = ['holderName', 'bankName', 'country', 'accountNumber', 'documentId'] as const;

/**
 * Solicitud de retiro: vista previa de comisión y neto con la regla del backend; el número de cuenta va enmascarado, sin autocompletado,
 * no se guarda en ningún almacenamiento ni caché (la mutación usa `gcTime: 0` y se resetea) y se borra del formulario al enviar.
 */
export function RequestForm({ summary }: { summary: WithdrawalSummary }) {
  const t = useTranslations('admin.withdrawals');
  const te = useTranslations('errors');
  const locale = useLocale();
  const { toast } = useToast();
  const qc = useQueryClient();
  const request = useRequestWithdrawal();
  const usd = (cents: number) => formatUsd(cents, locale);
  const schema = useMemo(() => schemaFor(summary.minCents, summary.availableCents), [summary.minCents, summary.availableCents]);

  /** Códigos del backend → texto propio (el `detail` del servidor no se muestra tal cual); el saldo se refresca si cambió. */
  const localize = (e: unknown): unknown => {
    if (!isApiError(e)) return e;
    const refresh = () => { void qc.invalidateQueries({ queryKey: withdrawalSummaryKey }); };
    switch (e.code) {
      case 'WITHDRAWAL_UNAVAILABLE': return new ApiError(e.status, e.code, t('errUnavailable'));
      // La comisión cambió desde la vista previa: nada se reservó; el resumen se relee y la vista previa muestra la nueva (F3).
      case 'WITHDRAWAL_TERMS_CHANGED': refresh(); return new ApiError(e.status, e.code, t('errTermsChanged'));
      case 'WITHDRAWAL_OPEN': refresh(); return new ApiError(e.status, e.code, t('errOpen'));
      case 'WITHDRAWAL_BELOW_MIN': refresh(); return new ApiError(e.status, e.code, t('errBelowMin', { min: usd(e.problem?.minCents ?? summary.minCents) }));
      case 'WITHDRAWAL_INSUFFICIENT':
        refresh();
        return new ApiError(e.status, e.code, t('errAboveAvailable', { available: usd(e.problem?.availableCents ?? summary.availableCents) }));
      case 'RATE_LIMITED': return new ApiError(e.status, e.code, t('errRateLimited'));   // el backend manda Retry-After: 60 (pista fija)
      default: return e;
    }
  };

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: DEFAULTS, fallbackError: te('network'),
    mutate: async (v) => {
      const body: WithdrawalRequestBody = {
        amountCents: usdToCents(v.amount)!,
        expectedCommissionPct: summary.commissionPct,
        method: v.method,
        destination: v.method === 'PAYPAL' ? { paypalEmail: v.paypalEmail } : {
          holderName: v.holderName, bankName: v.bankName, country: v.country.toUpperCase(), accountType: v.accountType,
          accountNumber: clean(v.accountNumber), documentId: v.documentId,
        },
      };
      try {
        await request.mutateAsync(body);
      } catch (e) {
        throw localize(e);
      } finally {
        request.reset();                           // suelta las variables (con el destino en claro) del observador
      }
    },
    onSuccess: () => { form.reset(DEFAULTS); toast({ title: t('requested'), tone: 'success' }); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const msg = (m?: string) => {
    if (m === 'belowMin') return t('errBelowMin', { min: usd(summary.minCents) });
    if (m === 'aboveAvailable') return t('errAboveAvailable', { available: usd(summary.availableCents) });
    return m !== undefined && m in ERR ? t(ERR[m as keyof typeof ERR]) : m;
  };
  const method = watch('method');
  const cents = usdToCents(watch('amount') ?? '');
  const preview = cents !== null && cents > 0 ? splitWithdrawal(cents, summary.commissionPct) : null;
  const changeMethod = (next: WithdrawalMethod) => {
    // Al volver a PayPal los datos bancarios ya escritos no se quedan en memoria del formulario.
    if (next === 'PAYPAL') for (const field of BANK_FIELDS) setValue(field, '');
    setValue('method', next);
  };

  return (
    <Card>
      <CardHeader>
        <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('formTitle')}</h2>
        <CardDescription>{summary.commissionPct > 0 ? t('formDescription', { min: usd(summary.minCents), pct: summary.commissionPct }) : t('formDescriptionFree', { min: usd(summary.minCents) })}</CardDescription>
      </CardHeader>
      <CardContent>
        <form onSubmit={onSubmit} noValidate autoComplete="off" className="grid max-w-xl gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="wd-amount" label={t('amount')} help={t('amountHelp', { available: usd(summary.availableCents) })} error={msg(errors.amount?.message)}>
            <Input id="wd-amount" inputMode="decimal" autoComplete="off" {...register('amount')} />
          </Field>
          <p aria-live="polite" className="min-h-6 text-sm text-fg-default">
            {preview ? (summary.commissionPct > 0 ? t('preview', { net: usd(preview.netCents), pct: summary.commissionPct, hours: summary.processingHours })
              : t('previewFree', { net: usd(preview.netCents), hours: summary.processingHours })) : null}
          </p>
          <div className="grid gap-3">
            <span id="wd-method" className="text-sm font-medium text-fg-primary">{t('method')}</span>
            <RadioGroup aria-labelledby="wd-method" orientation="horizontal" value={method} onValueChange={(v) => changeMethod(v as WithdrawalMethod)}
              options={[{ value: 'PAYPAL', label: t('methodPAYPAL') }, { value: 'BANK', label: t('methodBANK') }]} />
          </div>
          {method === 'PAYPAL' ? (
            <Field htmlFor="wd-paypal" label={t('paypalEmail')} error={msg(errors.paypalEmail?.message)}>
              <Input id="wd-paypal" type="email" autoComplete="off" spellCheck={false} {...register('paypalEmail')} />
            </Field>
          ) : (
            <>
              <Field htmlFor="wd-holder" label={t('holderName')} error={msg(errors.holderName?.message)}>
                <Input id="wd-holder" autoComplete="off" {...register('holderName')} />
              </Field>
              <Field htmlFor="wd-bank" label={t('bankName')} error={msg(errors.bankName?.message)}>
                <Input id="wd-bank" autoComplete="off" {...register('bankName')} />
              </Field>
              <Field htmlFor="wd-country" label={t('country')} help={t('countryHelp')} error={msg(errors.country?.message)}>
                <Input id="wd-country" autoComplete="off" maxLength={2} className="uppercase" {...register('country')} />
              </Field>
              <Field htmlFor="wd-type" label={t('accountType')}>
                <Select id="wd-type" value={watch('accountType')} onValueChange={(v) => setValue('accountType', v as BankAccountType)}
                  options={[{ value: 'SAVINGS', label: t('accountSAVINGS') }, { value: 'CHECKING', label: t('accountCHECKING') }]} />
              </Field>
              <Field htmlFor="wd-account" label={t('accountNumber')} help={t('accountHelp')} error={msg(errors.accountNumber?.message)}>
                <PasswordInput id="wd-account" autoComplete="off" spellCheck={false} showLabel={t('showAccount')} hideLabel={t('hideAccount')} {...register('accountNumber')} />
              </Field>
              <Field htmlFor="wd-doc" label={t('documentId')} error={msg(errors.documentId?.message)}>
                <Input id="wd-doc" autoComplete="off" {...register('documentId')} />
              </Field>
            </>
          )}
          <div><Button type="submit" loading={pending}>{t('submit')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
