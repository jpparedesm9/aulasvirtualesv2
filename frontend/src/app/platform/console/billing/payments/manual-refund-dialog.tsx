'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Input, Textarea, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { usdToCents } from '@/lib/platform-billing/format';
import { useManualRefund } from '@/lib/platform-withdrawals/hooks';
import type { ManualRefundBody, UnifiedPaymentRow } from '@/lib/platform-withdrawals/types';
import { checkFreeText, type FreeTextResult } from '@/lib/platform-withdrawals/validate';

/** Largos máximos del backend (`ManualRefundService.REFERENCE_MAX` y `NOTE_MAX`). */
const REFERENCE_MAX = 100;
const NOTE_MAX = 500;

type FieldName = 'amount' | 'reference' | 'note';
type FieldErrors = Partial<Record<FieldName, string>>;

/**
 * «Reembolso manual» de un cobro de membresía de PagoPlux (spec 2026-11-18 §4.7): el superadministrador ya devolvió el dinero fuera de la
 * aplicación y aquí solo se asienta (importe, referencia de ese reembolso y nota). El backend vuelve a validar todo; los errores de dominio
 * (referencia repetida, importe por encima de lo que queda) se muestran en su propio campo.
 */
export function ManualRefundDialog({ payment, onClose }: { payment: UnifiedPaymentRow | null; onClose: () => void }) {
  const t = useTranslations('platformBilling');
  const { toast } = useToast();
  const refund = useManualRefund();
  const submit = async (body: ManualRefundBody) => {
    if (!payment) return;
    await refund.mutateAsync({ paymentId: payment.id, body });
    toast({ title: t('manualRefundDone'), tone: 'success' });
    onClose();
  };
  return (
    <Dialog open={payment !== null} onOpenChange={(o) => { if (!o && !refund.isPending) onClose(); }}>
      {payment ? <ManualRefundContent payment={payment} pending={refund.isPending} onSubmit={submit} onCancel={onClose} /> : null}
    </Dialog>
  );
}

interface ContentProps { payment: UnifiedPaymentRow; pending: boolean; onSubmit: (body: ManualRefundBody) => Promise<void>; onCancel: () => void }

function ManualRefundContent({ payment, pending, onSubmit, onCancel }: ContentProps) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const [amount, setAmount] = useState('');
  const [reference, setReference] = useState('');
  const [note, setNote] = useState('');
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({});
  const [error, setError] = useState<string | null>(null);
  const usd = (cents: number) => formatUsd(cents, locale);
  const clear = (name: FieldName) => { setFieldErrors((prev) => ({ ...prev, [name]: undefined })); setError(null); };

  const textError = (check: FreeTextResult, required: string, max: number): string | undefined => {
    if (check.ok) return undefined;
    return check.error === 'required' ? required : check.error === 'tooLong' ? t('errManualTooLong', { max }) : t('errManualChars');
  };
  /** Lo que el backend rechazó: el campo que corresponde si lo dice su motivo (409) o un mensaje en el diálogo. */
  function failureOf(e: unknown): { field: FieldErrors; message: string | null } {
    if (!isApiError(e)) return { field: {}, message: te('network') };
    const reason = e.problem?.reason;
    if (e.status === 409 && reason === 'REFERENCE_TAKEN') return { field: { reference: t('errManualReferenceTaken') }, message: null };
    if (e.status === 409 && reason === 'EXCEEDS_REFUNDABLE') {
      const left = e.problem?.refundableCents;
      return { field: { amount: typeof left === 'number' ? t('errManualExceeds', { amount: usd(left) }) : t('errManualExceedsUnknown') }, message: null };
    }
    if (e.status === 422 && reason === 'NOT_PAGOPLUX_MEMBERSHIP') return { field: {}, message: t('errManualNotAllowed') };
    return { field: {}, message: e.status === 429 ? te('rateLimited') : te('generic') };
  }

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (pending) return;
    const cents = usdToCents(amount);
    const ref = checkFreeText(reference, REFERENCE_MAX);
    const text = checkFreeText(note, NOTE_MAX);
    const errors: FieldErrors = {
      amount: cents === null || cents < 1 ? t('errManualAmount') : cents > payment.amountCents ? t('errManualAmountMax', { max: usd(payment.amountCents) }) : undefined,
      reference: textError(ref, t('errManualReferenceRequired'), REFERENCE_MAX),
      note: textError(text, t('errManualNoteRequired'), NOTE_MAX),
    };
    setFieldErrors(errors);
    setError(null);
    if (errors.amount || errors.reference || errors.note || cents === null || !ref.ok || !text.ok) return;
    try {
      await onSubmit({ amountCents: cents, reference: ref.value, note: text.value });
    } catch (e) {
      const failure = failureOf(e);
      setFieldErrors(failure.field);
      setError(failure.message);
    }
  };

  return (
    <DialogContent title={t('manualRefundTitle')}
      description={t('manualRefundDetail', { tenant: payment.tenantSlug, amount: usd(payment.amountCents), date: f.dateTime(new Date(payment.at), { dateStyle: 'medium' }) })}
      onEscapeKeyDown={(e) => { if (pending) e.preventDefault(); }} onInteractOutside={(e) => { if (pending) e.preventDefault(); }}>
      <form noValidate onSubmit={(e) => { void submit(e); }} className="grid gap-6">
        <p className="text-sm text-fg-muted">{t('manualRefundBody')}</p>
        <Field htmlFor="mr-amount" label={t('manualRefundAmount')} help={t('manualRefundAmountHelp', { max: usd(payment.amountCents) })} error={fieldErrors.amount}>
          <Input id="mr-amount" inputMode="decimal" autoComplete="off" value={amount} disabled={pending} onChange={(ev) => { setAmount(ev.target.value); clear('amount'); }} />
        </Field>
        <Field htmlFor="mr-reference" label={t('manualRefundReference')} help={t('manualRefundReferenceHelp', { max: REFERENCE_MAX })} error={fieldErrors.reference}>
          <Input id="mr-reference" maxLength={REFERENCE_MAX} autoComplete="off" value={reference} disabled={pending} onChange={(ev) => { setReference(ev.target.value); clear('reference'); }} />
        </Field>
        <Field htmlFor="mr-note" label={t('manualRefundNote')} help={t('manualRefundNoteHelp', { max: NOTE_MAX })} error={fieldErrors.note}>
          <Textarea id="mr-note" maxLength={NOTE_MAX} value={note} disabled={pending} onChange={(ev) => { setNote(ev.target.value); clear('note'); }} />
        </Field>
        {error ? <Alert tone="danger">{error}</Alert> : null}
        <DialogFooter className="mt-0">
          <Button variant="secondary" disabled={pending} onClick={onCancel}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending}>{t('manualRefundSubmit')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}
