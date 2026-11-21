'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, Field, KeyValue, Select, Textarea, useToast } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { membershipApi } from '@/lib/membership/api';
import { goToPayPal } from '@/lib/membership/approval';
import { useCancelMembership, useKeepMembership, useMyMembership, useRenewMembership } from '@/lib/membership/hooks';
import { myMembershipKey } from '@/lib/membership/keys';
import type { CancelBody, CancelReasonCode, MemberStatus, MyMembership } from '@/lib/membership/types';
import { goToCheckout } from '@/lib/pagoplux/checkout-url';
import { ProfilesLine } from '@/components/billing/profiles-line';

const REASONS: CancelReasonCode[] = ['PRICE', 'NOT_USING', 'CONTENT', 'TECHNICAL', 'OTHER'];
const MAX_REASON_TEXT = 500;
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

const TONE: Record<MemberStatus, 'success' | 'warning' | 'neutral'> = { ACTIVE: 'success', PAST_DUE: 'warning', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral' };

/**
 * «Mi membresía» (spec B §5 y cancelación §4): estado, precio CONTRATADO (no el de la oferta de hoy), próximo cobro o fin, y cancelar la suscripción
 * (dos clics: botón y confirmar; el motivo es opcional) o mantener la cancelada (aprobarla de nuevo en PayPal, con el primer cobro al fin de lo pagado).
 * Si se vuelve de PayPal tras mantenerla (`returnSubscriptionId`), se concilia la sucesora con el mismo endpoint público de la inscripción y se relee la vista.
 * El backend corta el acceso al instante cuando la membresía no es de PayPal ni de PagoPlux o ya pasó el fin del periodo (gracia por cobro fallido);
 * en ese caso el texto de confirmación lo dice en vez de prometer una fecha.
 * Una membresía de PagoPlux es prepago (un mes por pago): muestra hasta cuándo está pagada, ofrece «Renovar» (otro pago en `/pagar`) y nunca
 * «Mantener» (es de PayPal); cancelarla conserva el acceso ya pagado hasta esa fecha.
 */
export function MyMembershipView({ initial, locale, returnSubscriptionId = null, pollMs = 2000, pollMaxMs = 20_000 }:
  { initial: MyMembership; locale: string; returnSubscriptionId?: string | null; pollMs?: number; pollMaxMs?: number }) {
  const t = useTranslations('membership.me');
  const tm = useTranslations('membership');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const format = useFormatter();
  const { toast } = useToast();
  const query = useMyMembership(initial);
  const data = query.data ?? initial;
  const cancel = useCancelMembership();
  const keep = useKeepMembership();
  const renew = useRenewMembership();
  const qc = useQueryClient();
  const [confirming, setConfirming] = useState(false);
  const [keeping, setKeeping] = useState(false);
  const [reason, setReason] = useState<CancelReasonCode | 'NONE'>('NONE');
  const [reasonText, setReasonText] = useState('');
  const [returning, setReturning] = useState<'checking' | 'error' | null>(returnSubscriptionId ? 'checking' : null);
  const returned = useRef(false);
  const mounted = useRef(true);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);
  useEffect(() => {
    // Una sola vez al volver de PayPal (sobrevive al doble efecto de StrictMode): concilia la sucesora y relee la vista.
    if (!returnSubscriptionId || returned.current) return;
    returned.current = true;
    void (async () => {
      try {
        let r = await membershipApi.afterReturn(returnSubscriptionId);
        for (let waited = 0; r.status === 'PENDING' && waited < pollMaxMs && mounted.current; waited += pollMs) {
          await sleep(pollMs);
          r = await membershipApi.afterReturn(returnSubscriptionId);
        }
        await qc.invalidateQueries({ queryKey: myMembershipKey });
        if (mounted.current) setReturning(null);
      } catch {
        if (mounted.current) setReturning('error');
      }
      window.history.replaceState(null, '', window.location.pathname);
    })();
  }, [returnSubscriptionId, pollMs, pollMaxMs, qc]);
  const s = data.subscription;
  const open = s !== null && (s.status === 'ACTIVE' || s.status === 'PAST_DUE' || s.status === 'PENDING');

  const failed = query.isError ? (
    <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => { void query.refetch(); }}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
  ) : null;

  if (s === null || !open) {
    const ended = s !== null;   // EXPIRED / CANCELLED: tuvo una y ya no está abierta
    return (
      <div className="grid gap-7">
        {failed}
        {data.offer.enabled ? (
          <Card>
            <div className="flex flex-wrap items-center justify-between gap-6">
              <p className="text-sm text-fg-default">{ended ? t('ended') : t('none')}</p>
              <Link href="/unirse" variant="button">{ended ? t('rejoin') : t('joinCta')}</Link>
            </div>
          </Card>
        ) : <Alert tone="info">{t('notOffered')}</Alert>}
      </div>
    );
  }

  const date = (iso: string | null) => (iso ? format.dateTime(new Date(iso), { dateStyle: 'long' }) : '—');
  const price = s.priceCents === 0 ? t('free') : t('perMonth', { price: formatUsd(s.priceCents, locale) });
  const periodEnded = s.currentPeriodEnd !== null && new Date(s.currentPeriodEnd) <= new Date();
  const prepaid = s.source === 'PAGOPLUX';
  const immediate = (s.source !== 'PAYPAL' && !prepaid) || s.currentPeriodEnd === null || periodEnded;
  const cancelled = s.cancelAtPeriodEnd || s.cancelRequestedAt !== null;
  const successor = s.successor;
  const canCancel = s.status !== 'PENDING' && (!cancelled || successor !== null);
  const canKeep = !prepaid && cancelled && successor === null && s.keepAvailable;
  const canRenew = prepaid && s.status !== 'PENDING';
  const dateRow = cancelled ? t('endsOn') : s.status === 'ACTIVE' ? t(prepaid ? 'paidUntil' : 'nextCharge') : null;
  const items = [
    { label: t('status'), value: <Badge tone={TONE[s.status]}>{tm(`status.${s.status}`)}</Badge> },
    { label: t('price'), value: price },
    ...(s.currentPeriodEnd && dateRow ? [{ label: dateRow, value: date(s.currentPeriodEnd) }] : []),
  ];
  const openCancel = () => { setReason('NONE'); setReasonText(''); setConfirming(true); };
  const confirm = async () => {
    const body: CancelBody = {};
    if (reason !== 'NONE') body.reasonCode = reason;
    if (reasonText.trim()) body.reasonText = reasonText.trim();
    await cancel.mutateAsync(body);
    setConfirming(false);
    toast({ title: t('cancelled'), tone: 'success' });
  };
  const confirmKeep = async () => {
    const { approveUrl } = await keep.mutateAsync();
    goToPayPal(approveUrl);   // navegación completa: el diálogo queda abierto hasta que el navegador cambie de página
  };
  // «Renovar»: la fila de PagoPlux se paga en `/pagar` (navegación completa); si el servidor la rechaza se avisa y se puede reintentar.
  const onRenew = async () => {
    try {
      const { payUrl } = await renew.mutateAsync();
      goToCheckout(payUrl);
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    }
  };
  const onError = (error: unknown) => {
    // 409: el estado cambió desde que se cargó la pantalla (ya estaba cancelada o su alta sigue pendiente): se relee y se cierra.
    if (isApiError(error) && error.status === 409) {
      setConfirming(false);
      setKeeping(false);
      void query.refetch();
    }
    toast({ title: te('generic'), tone: 'danger' });
  };
  return (
    <div className="grid gap-7">
      {failed}
      {s.status === 'PENDING' ? <Alert tone="info" action={<Link href="/unirse">{t('resume')}</Link>}>{t(prepaid ? 'pendingPagoPlux' : 'pending')}</Alert> : null}
      {s.status === 'PAST_DUE' ? <Alert tone="warning">{t('pastDue')}</Alert> : null}
      {returning === 'checking' ? <Alert tone="info">{t('returnChecking')}</Alert> : null}
      {returning === 'error' ? <Alert tone="warning">{t('returnError')}</Alert> : null}
      {successor ? <Alert tone="success">{t('successor', { date: date(successor.firstChargeAt) })}</Alert> : cancelled ? <Alert tone="info">{t('cancelling')}</Alert> : null}
      <Card>
        <KeyValue columns={2} items={items} />
        {canCancel || canKeep || canRenew ? (
          <div className="mt-8 flex flex-wrap items-center gap-4">
            {canCancel ? <Button variant="secondary" onClick={openCancel}>{immediate ? t('cancelFree') : t('cancel')}</Button> : null}
            {canKeep ? <Button onClick={() => setKeeping(true)}>{t('keep')}</Button> : null}
            {canRenew ? <Button loading={renew.isPending} onClick={() => void onRenew()}>{t('renew')}</Button> : null}
          </div>
        ) : null}
      </Card>
      <ProfilesLine scope="PERSONAL" onlyWithProfiles />
      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        {confirming ? (
          <AlertDialogContent tone="danger" title={t('cancelTitle')} confirmLabel={t('cancelConfirm')} cancelLabel={tc('cancel')} onConfirm={confirm} onError={onError}
            description={(
              <div className="grid gap-6">
                <p>{immediate ? t('cancelFreeBody') : t('cancelBody', { date: date(s.currentPeriodEnd) })}</p>
                <Field htmlFor="cancel-reason" label={t('reasonLabel')}>
                  <Select id="cancel-reason" value={reason} onValueChange={(v) => setReason(v === 'NONE' ? 'NONE' : REASONS.find((r) => r === v) ?? 'NONE')}
                    options={[{ value: 'NONE', label: t('reasonNone') }, ...REASONS.map((r) => ({ value: r, label: t(`reasons.${r}`) }))]} />
                </Field>
                <Field htmlFor="cancel-reason-text" label={t('reasonTextLabel')}>
                  <Textarea id="cancel-reason-text" maxLength={MAX_REASON_TEXT} value={reasonText} onChange={(e) => setReasonText(e.target.value)} />
                </Field>
              </div>
            )} />
        ) : null}
      </AlertDialog>
      <AlertDialog open={keeping} onOpenChange={setKeeping}>
        {keeping ? (
          <AlertDialogContent title={t('keepTitle')} confirmLabel={t('keepConfirm')} cancelLabel={tc('cancel')} onConfirm={confirmKeep} onError={onError}
            description={(
              <div className="grid gap-4">
                <p>{t('keepBody', { date: date(s.currentPeriodEnd) })}</p>
                {s.keepPriceCents !== null && s.keepPriceCents !== s.priceCents ? <p>{t('keepPrice', { price: formatUsd(s.keepPriceCents, locale) })}</p> : null}
              </div>
            )} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
