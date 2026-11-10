'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useRef, useState } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, CardContent, CardDescription, CardHeader, CopyField, Dialog, DialogContent, DialogFooter,
  Field, Input, KeyValue, Link, Stat, Textarea, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useApproveWithdrawal, useMarkWithdrawalPaid, useRejectWithdrawal, useWithdrawalDetail } from '@/lib/platform-withdrawals/hooks';
import type { PlatformWithdrawalDetail } from '@/lib/platform-withdrawals/types';
import { REASON_MAX, REFERENCE_MAX, checkFreeText } from '@/lib/platform-withdrawals/validate';
import { WITHDRAWAL_STATUS_TONE } from '@/lib/withdrawals/types';

export interface WithdrawalDetailProps { id: string; initial: PlatformWithdrawalDetail }

type Action = 'approve' | 'reject' | 'paid';

/**
 * Detalle de un retiro (spec C §6): datos para pagar (lectura auditada), saldo de la institución, acciones e historial.
 * El destino llega descifrado desde el servidor (page.tsx): viaja en el HTML/RSC y queda en la caché del router de Next y en la
 * caché de atrás/adelante del navegador, de modo que volver atrás puede mostrarlo sin una nueva lectura auditada. Este componente
 * no lo escribe en el almacenamiento del navegador, en registros ni en avisos (la copia de React Query se descarta a los segundos);
 * el único acceso es el botón «Copiar» de cada campo.
 */
export function WithdrawalDetail({ id, initial }: WithdrawalDetailProps) {
  const t = useTranslations('platformWithdrawals');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const { data = initial } = useWithdrawalDetail(id, initial);
  const approve = useApproveWithdrawal(id);
  const reject = useRejectWithdrawal(id);
  const paid = useMarkWithdrawalPaid(id);
  const [action, setAction] = useState<Action | null>(null);
  const [text, setText] = useState('');
  const [textError, setTextError] = useState<string | null>(null);
  const w = data.withdrawal;
  const d = data.destination;
  // Sin destino legible (otra clave, dato dañado o sin clave en el servidor) no se aprueba ni se paga: solo se puede rechazar (F1).
  const readable = data.destinationReadable !== false && d !== null;
  // Los retiros nuevos no llevan comisión (se cobra en cada venta); los antiguos conservan la suya.
  const hasCommission = w.commissionCents > 0;
  const usd = (cents: number) => formatUsd(cents, locale);
  const when = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' }) : '—');
  // Cada apertura/cierre del diálogo es una «sesión»: el resultado de una petición de una sesión cerrada no toca el estado.
  const session = useRef(0);
  const pending = reject.isPending || paid.isPending;
  const open = (next: Action) => { session.current += 1; setText(''); setTextError(null); setAction(next); };
  const close = () => { session.current += 1; setAction(null); setText(''); setTextError(null); };
  const failed = (e: unknown) => {
    const title = !isApiError(e) ? te('generic')
      : e.status === 429 ? te('rateLimited')
        : e.status === 409 ? (e.code === 'CONFLICT' ? t('errReferenceTaken') : e.code === 'WITHDRAWAL_BALANCE_NEGATIVE' ? t('negativeBalance') : t('errState'))
          : e.message || te('generic');
    toast({ title, tone: 'danger' });
  };
  const submitText = async () => {
    const check = checkFreeText(text, action === 'reject' ? REASON_MAX : REFERENCE_MAX);
    if (!check.ok) {
      setTextError(check.error === 'required' ? t('errRequired')
        : check.error === 'tooLong' ? t('errTooLong', { max: action === 'reject' ? REASON_MAX : REFERENCE_MAX }) : t('errInvalidChars'));
      return;
    }
    setTextError(null);
    const mine = session.current;
    try {
      if (action === 'reject') {
        await reject.mutateAsync(check.value);
        toast({ title: t('rejected'), tone: 'success' });
      } else {
        await paid.mutateAsync(check.value);
        toast({ title: t('paid'), tone: 'success' });
      }
      if (session.current === mine) close();
    } catch (e) {
      if (session.current !== mine) { failed(e); return; }
      // La referencia repetida se corrige en el propio campo; un cambio de estado cierra el diálogo (la acción ya no aplica).
      if (isApiError(e) && e.status === 409 && e.code === 'CONFLICT' && action === 'paid') setTextError(t('errReferenceTaken'));
      else {
        failed(e);
        if (isApiError(e) && e.status === 409) close();
      }
    }
  };
  const confirmApprove = async () => {
    await approve.mutateAsync();
    toast({ title: t('approved'), tone: 'success' });
    close();
  };
  const copy = { copyLabel: t('copy'), copiedLabel: t('copied') };

  return (
    <div className="grid gap-7">
      <div className="flex flex-wrap items-center gap-4">
        <Badge tone={WITHDRAWAL_STATUS_TONE[w.status]} dot>{t(`status${w.status}`)}</Badge>
        <span className="text-sm text-fg-muted">{t('requestedOn', { date: when(w.requestedAt) })}</span>
        <Link href={`/console/billing/ledger/${w.tenantId}`}>{t('viewLedger', { tenant: w.tenantName ?? w.tenantSlug ?? '' })}</Link>
      </div>
      <div className={hasCommission ? 'grid gap-6 sm:grid-cols-3' : 'grid gap-6 sm:grid-cols-2'}>
        <Stat label={t('colGross')} value={usd(w.grossCents)} />
        {hasCommission ? <Stat label={t('commissionLabel', { pct: w.commissionPct })} value={usd(w.commissionCents)} /> : null}
        <Stat label={t('colNet')} value={usd(w.netCents)} tone="accent" />
      </div>
      {w.tenantAvailableCents < 0 && (w.status === 'REQUESTED' || w.status === 'APPROVED') ? <Alert tone="danger">{t('negativeBalance')}</Alert> : null}
      <section aria-label={t('colBalance')}>
        <KeyValue columns={2} items={[
          { label: `${t('colBalance')} · ${t('ledgerAvailable')}`, value: usd(w.tenantAvailableCents) },
          { label: `${t('colBalance')} · ${t('ledgerPending')}`, value: usd(data.tenantPendingCents) },
        ]} />
      </section>

      <Card>
        <CardHeader>
          <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('destinationTitle', { method: t(`method${w.method}`) })}</h2>
          <CardDescription>{t('destinationAudited')}</CardDescription>
        </CardHeader>
        <CardContent className="grid gap-6">
          {!readable || !d ? (
            <Alert tone="danger">{data.destinationIssue === 'WITHDRAWAL_UNAVAILABLE' ? t('destinationNoKey') : t('destinationUnreadable')}</Alert>
          ) : d.method === 'PAYPAL' ? (
            <CopyField label={t('paypalEmail')} value={d.paypalEmail ?? ''} {...copy} />
          ) : (
            <>
              <KeyValue columns={2} items={[
                { label: t('holderName'), value: d.holderName ?? '—' },
                { label: t('bankName'), value: d.bankName ?? '—' },
                { label: t('country'), value: d.country ?? '—' },
                { label: t('accountType'), value: d.accountType ? t(`account${d.accountType}`) : '—' },
              ]} />
              <CopyField label={t('accountNumber')} value={d.accountNumber ?? ''} {...copy} />
              <CopyField label={t('documentId')} value={d.documentId ?? ''} {...copy} />
            </>
          )}
        </CardContent>
      </Card>

      {w.status === 'PAID' ? <Alert tone="success">{t('paidWith', { ref: w.paidReference ?? '', date: when(w.paidAt) })}</Alert> : null}
      {w.status === 'REJECTED' ? <Alert tone="info">{t('rejectedWith', { reason: w.rejectReason ?? '' })}</Alert> : null}
      {w.status === 'REQUESTED' || w.status === 'APPROVED' ? (
        <div className="flex flex-wrap gap-4">
          {w.status === 'REQUESTED' ? <Button disabled={!readable} onClick={() => open('approve')}>{t('approve')}</Button> : null}
          {w.status === 'APPROVED' ? <Button disabled={!readable} onClick={() => open('paid')}>{t('markPaid')}</Button> : null}
          <Button variant="secondary" onClick={() => open('reject')}>{t('reject')}</Button>
        </div>
      ) : null}

      <section aria-labelledby="wd-events" className="grid gap-4">
        <h2 id="wd-events" className="text-lg font-semibold tracking-tight text-fg-primary">{t('eventsTitle')}</h2>
        <ol className="grid gap-3 text-sm">
          {data.events.map((e, i) => (
            <li key={`${i}-${e.action}-${e.at}`}>
              <span className="font-medium text-fg-primary">{t(`event${e.action}`)}</span>{' '}
              <span className="text-fg-muted">· {t(e.actorKind === 'TENANT_USER' ? 'byTenant' : 'byPlatform')} · {when(e.at)}</span>
              {e.detail ? <span className="block text-fg-default">{e.detail}</span> : null}
            </li>
          ))}
        </ol>
      </section>

      <AlertDialog open={action === 'approve'} onOpenChange={(o) => { if (!o) close(); }}>
        <AlertDialogContent title={t('approveTitle')} description={t('approveBody', { net: usd(w.netCents) })} confirmLabel={t('approve')}
          cancelLabel={tc('cancel')} onConfirm={confirmApprove} onError={(e) => { close(); failed(e); }} />
      </AlertDialog>
      <Dialog open={action === 'reject' || action === 'paid'} onOpenChange={(o) => { if (!o && !pending) close(); }}>
        <DialogContent title={action === 'reject' ? t('rejectTitle') : t('paidTitle')}
          onEscapeKeyDown={(ev) => { if (pending) ev.preventDefault(); }} onInteractOutside={(ev) => { if (pending) ev.preventDefault(); }}
          description={action === 'reject' ? t('rejectBody', { amount: usd(w.grossCents) }) : t('paidBody', { net: usd(w.netCents) })}>
          <form noValidate onSubmit={(ev) => { ev.preventDefault(); void submitText(); }} className="grid gap-6">
            {action === 'reject' ? (
              <Field htmlFor="wd-reason" label={t('reason')} error={textError ?? undefined}>
                <Textarea id="wd-reason" maxLength={REASON_MAX} value={text} onChange={(ev) => setText(ev.target.value)} />
              </Field>
            ) : (
              <Field htmlFor="wd-reference" label={t('reference')} help={t('referenceHelp')} error={textError ?? undefined}>
                <Input id="wd-reference" maxLength={REFERENCE_MAX} autoComplete="off" value={text} onChange={(ev) => setText(ev.target.value)} />
              </Field>
            )}
            <DialogFooter className="mt-0">
              <Button variant="secondary" disabled={pending} onClick={close}>{tc('cancel')}</Button>
              <Button type="submit" loading={pending}>{action === 'reject' ? t('reject') : t('markPaid')}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </div>
  );
}
