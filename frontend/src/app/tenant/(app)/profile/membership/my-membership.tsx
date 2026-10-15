'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, KeyValue, useToast } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useCancelMembership, useMyMembership } from '@/lib/membership/hooks';
import type { MemberStatus, MyMembership } from '@/lib/membership/types';

const TONE: Record<MemberStatus, 'success' | 'warning' | 'neutral'> = { ACTIVE: 'success', PAST_DUE: 'warning', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral' };

/**
 * «Mi membresía» (spec B §5): estado, precio CONTRATADO (no el de la oferta de hoy), próximo cobro o fin, y cancelar la renovación.
 * El backend corta el acceso al instante cuando la membresía no es de PayPal o ya pasó el fin del periodo (gracia por cobro fallido);
 * en ese caso el texto de confirmación lo dice en vez de prometer una fecha.
 */
export function MyMembershipView({ initial, locale }: { initial: MyMembership; locale: string }) {
  const t = useTranslations('membership.me');
  const tm = useTranslations('membership');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const format = useFormatter();
  const { toast } = useToast();
  const query = useMyMembership(initial);
  const data = query.data ?? initial;
  const cancel = useCancelMembership();
  const [confirming, setConfirming] = useState(false);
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
  const immediate = s.source !== 'PAYPAL' || s.currentPeriodEnd === null || periodEnded;
  const dateRow = s.cancelAtPeriodEnd ? t('endsOn') : s.status === 'ACTIVE' ? t('nextCharge') : null;
  const items = [
    { label: t('status'), value: <Badge tone={TONE[s.status]}>{tm(`status.${s.status}`)}</Badge> },
    { label: t('price'), value: price },
    ...(s.currentPeriodEnd && dateRow ? [{ label: dateRow, value: date(s.currentPeriodEnd) }] : []),
  ];
  const confirm = async () => {
    await cancel.mutateAsync();
    setConfirming(false);
    toast({ title: t('cancelled'), tone: 'success' });
  };
  const onError = (error: unknown) => {
    // 409: el estado cambió desde que se cargó la pantalla (ya estaba cancelada o su alta sigue pendiente): se relee y se cierra.
    if (isApiError(error) && error.status === 409) {
      setConfirming(false);
      void query.refetch();
    }
    toast({ title: te('generic'), tone: 'danger' });
  };
  return (
    <div className="grid gap-7">
      {failed}
      {s.status === 'PENDING' ? <Alert tone="info" action={<Link href="/unirse">{t('resume')}</Link>}>{t('pending')}</Alert> : null}
      {s.status === 'PAST_DUE' ? <Alert tone="warning">{t('pastDue')}</Alert> : null}
      {s.cancelAtPeriodEnd ? <Alert tone="info">{t('cancelling')}</Alert> : null}
      <Card>
        <KeyValue columns={2} items={items} />
        {s.status !== 'PENDING' && !s.cancelAtPeriodEnd ? (
          <div className="mt-8"><Button variant="secondary" onClick={() => setConfirming(true)}>{immediate ? t('cancelFree') : t('cancel')}</Button></div>
        ) : null}
      </Card>
      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        {confirming ? (
          <AlertDialogContent tone="danger" title={t('cancelTitle')} description={immediate ? t('cancelFreeBody') : t('cancelBody', { date: date(s.currentPeriodEnd) })}
            confirmLabel={t('cancelConfirm')} cancelLabel={tc('cancel')} onConfirm={confirm} onError={onError} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
