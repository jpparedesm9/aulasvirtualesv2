'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import NextLink from 'next/link';
import { useState, type ReactNode } from 'react';
import * as z from 'zod/mini';
import { PageHeader } from '@/components/app/page-header';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Breadcrumbs, Button, Card, CardContent, CardHeader, Dialog, DialogContent, DialogFooter, Field, Input,
  KeyValue, QuotaBar, Select, Switch, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, Textarea, useToast,
} from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { BillingPlanView, BillingSubscriptionStatus, CreditView, PaymentRow, PlatformSubscriptionView, TenantBillingDetail } from '@/lib/api/types';
import { PLAN_CANCEL_REASONS, type PlanCancelReasonCode, type Quota } from '@/lib/billing/types';
import { formatUsd } from '@/lib/billing/money';
import { LedgerAdjustmentDialog } from './ledger-adjustment-dialog';
import type { LedgerAdjustmentResult } from '@/lib/platform-billing/api';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { STATUS_TONE } from '@/lib/platform-billing/format';
import { useGrantCredits, useGrantSubscription, useRevokeSubscription, useSetExemption, useTenantBilling } from '@/lib/platform-billing/hooks';
import { toIsoOrNull } from '@/lib/utils/datetime';

export interface TenantBillingViewProps { tenantId: string; initial: TenantBillingDetail; plans: BillingPlanView[] }

/** Detalle de cobros de una institución: plan vigente, cambio programado, historial y pagos, con asignación y retirada de plan manual (spec §6.6). */
export function TenantBillingView({ tenantId, initial, plans }: TenantBillingViewProps) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const { data: detail = initial, refetch } = useTenantBilling(tenantId, initial);
  const revoke = useRevokeSubscription(tenantId);
  const exemption = useSetExemption(tenantId);
  const [granting, setGranting] = useState(false);
  const [revoking, setRevoking] = useState(false);
  const [crediting, setCrediting] = useState(false);
  const [adjusting, setAdjusting] = useState(false);
  // No hay GET del saldo: se muestra el que devolvió el último ajuste hecho en esta página.
  const [ledger, setLedger] = useState<LedgerAdjustmentResult | null>(null);
  const [exemptNote, setExemptNote] = useState('');

  const { tenant: { tenant, usedUsers, exempt }, current, scheduled, history, payments, entitlement, exemptionNote, credits } = detail;
  const toggleExempt = async (on: boolean) => {
    try {
      const d = await exemption.mutateAsync(on ? { exempt: true, note: exemptNote.trim() || undefined } : { exempt: false });
      toast({ title: t('exemptSaved'), tone: 'success' });
      void d;
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    }
  };
  const usage = (label: string, q: Quota) => (
    <QuotaBar key={label} label={label} value={q.limit === null ? Math.min(q.used, Math.max(q.used * 4, 1)) : Math.min(q.used, Math.max(q.limit, 1))} max={q.limit === null ? Math.max(q.used * 4, 1) : Math.max(q.limit, 1)}
      valueText={`${q.limit === null ? t('usageUnlimited', { used: q.used }) : t('usageOf', { used: q.used, limit: q.limit })}${q.credits > 0 ? ` · ${t('usageCredits', { n: q.credits })}` : ''}`} statusText="" hideStatus />
  );
  const hasManual = current?.source === 'MANUAL' || scheduled?.source === 'MANUAL';
  const date = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium' }) : '—');
  const users = tenant.maxUsers === null ? t('usersUnlimited', { used: usedUsers }) : `${usedUsers}/${tenant.maxUsers}`;
  const statusBadge = (s: BillingSubscriptionStatus | null) => <Badge tone={s ? STATUS_TONE[s] : 'neutral'} dot>{t(`status${s ?? 'FREE'}`)}</Badge>;
  const cancelReason = (code: string | null) => (code && (PLAN_CANCEL_REASONS as readonly string[]).includes(code) ? t(`cancelReasons.${code as PlanCancelReasonCode}`) : t('cancelNoReason'));
  const planName = (s: PlatformSubscriptionView) => s.planName ?? s.planCode ?? '—';

  const confirmRevoke = async () => {
    await revoke.mutateAsync();
    toast({ title: t('revoked'), tone: 'success' });
    setRevoking(false);
  };
  const onRevokeError = (e: unknown) => {
    if (isApiError(e) && e.status === 409) {
      // Ya no hay plan manual (otra pestaña lo retiró): se cierra y se vuelve a leer el estado real.
      setRevoking(false);
      void refetch();
      toast({ title: t('errNoManual'), tone: 'danger' });
      return;
    }
    toast({ title: isApiError(e) && e.status === 502 ? t('errPaypal') : te('generic'), tone: 'danger' });
  };

  return (
    <>
      <PageHeader title={tenant.name}
        description={<><span className="font-mono">{tenant.slug}</span>{' · '}<NextLink href={`/console/tenants/${tenant.tenantId}`} className="rounded-sm text-fg-link hover:underline focus-visible:focus-ring">{t('viewTenant')}<LinkPendingReporter /></NextLink></>}
        breadcrumbs={<Breadcrumbs ariaLabel={tc('breadcrumbs')} items={[{ label: t('subsTitle'), href: '/console/billing/subscriptions' }, { label: tenant.name }]} />}
        actions={<>
          {hasManual ? <Button variant="secondary" onClick={() => setRevoking(true)}>{t('revokeManual')}</Button> : null}
          <Button variant="secondary" onClick={() => setAdjusting(true)}>{t('ledgerAdjust')}</Button>
          <Button variant="secondary" onClick={() => setCrediting(true)}>{t('creditGrant')}</Button>
          <Button onClick={() => setGranting(true)}>{t('grantPlan')}</Button>
        </>} />

      <div className="grid gap-9">
        <div className="grid gap-9 lg:grid-cols-2">
          <Section title={t('currentTitle')} id="tb-current">
            <KeyValue columns={2} items={[
              { label: t('lblPlan'), value: current ? planName(current) : tenant.planCode },
              { label: t('colPeriod'), value: current ? t(`period${current.period}`) : '—' },
              { label: t('lblSource'), value: current ? t(`source${current.source}`) : '—' },
              { label: t('lblStatus'), value: statusBadge(current?.status ?? null) },
              { label: t('lblEnd'), value: <>{date(current?.currentPeriodEnd ?? null)}{current?.cancelAtPeriodEnd ? <span className="block text-xs text-fg-muted">{t('cancelsAtEnd')}</span> : null}</> },
              { label: t('lblUsers'), value: <span className="tabular-nums">{users}</span> },
              ...(current?.note ? [{ label: t('lblNote'), value: current.note }] : []),
              ...(current?.cancelRequestedAt ? [
                { label: t('cancelRequestedTitle'), value: f.dateTime(new Date(current.cancelRequestedAt), { dateStyle: 'medium' }) },
                ...(current.cancelOrigin ? [{ label: t('cancelOriginLabel'), value: t(`cancelOrigins.${current.cancelOrigin}`) }] : []),
                { label: t('cancelReasonLabel'), value: <>{cancelReason(current.cancelReasonCode)}{current.cancelReasonText ? <span className="block text-xs text-fg-muted">{current.cancelReasonText}</span> : null}</> },
              ] : []),
            ]} />
            {current ? null : <p className="mt-6 text-sm text-fg-muted">{t('freePlanNote')}</p>}
          </Section>
          <Section title={t('scheduledTitle')} id="tb-scheduled">
            {scheduled ? (
              <KeyValue columns={2} items={[
                { label: t('lblPlan'), value: planName(scheduled) },
                { label: t('colPeriod'), value: t(`period${scheduled.period}`) },
                { label: t('lblSource'), value: t(`source${scheduled.source}`) },
                { label: t('colFrom'), value: date(scheduled.effectiveFrom) },
              ]} />
            ) : <p className="text-sm text-fg-muted">{t('scheduledNone')}</p>}
          </Section>
        </div>

        <div className="grid gap-9 lg:grid-cols-2">
          <Section title={t('exemptTitle')} id="tb-exempt">
            <div className="grid gap-6">
              <p className="text-sm text-fg-muted">{t('exemptBody')}</p>
              <Switch id="tb-exempt-switch" label={<>{t('exemptSwitch')}{exempt ? <> <Badge tone="info" size="sm">{t('exemptBadge')}</Badge></> : null}</>} checked={exempt} disabled={exemption.isPending} onCheckedChange={(on) => void toggleExempt(on)} />
              {exempt ? (exemptionNote ? <p className="text-sm text-fg-default">{t('exemptNote')}: {exemptionNote}</p> : null) : (
                <Field htmlFor="tb-exempt-note" label={t('exemptNote')} help={t('exemptNoteHelp')}>
                  <Input id="tb-exempt-note" maxLength={500} value={exemptNote} onChange={(e) => setExemptNote(e.target.value)} />
                </Field>
              )}
            </div>
          </Section>
          <Section title={t('usageTitle')} id="tb-usage">
            <div className="grid gap-5">
              <p className="text-sm text-fg-muted">{t('usageActiveUsers')}: <span className="tabular-nums">{users}</span></p>
              {usage(t('usageAi'), entitlement.quotas.aiCalls)}
              {usage(t('usageMeetings'), entitlement.quotas.meetingMinutes)}
              {usage(t('usageRecording'), entitlement.quotas.recordingMinutes)}
              {usage(t('usageTranscription'), entitlement.quotas.transcriptionMinutes)}
            </div>
          </Section>
        </div>

        {ledger ? (
          <Section title={t('ledgerTitle')} id="tb-ledger">
            <KeyValue columns={2} items={[
              { label: t('ledgerAvailable'), value: <span className="tabular-nums">{formatUsd(ledger.availableCents, locale)}</span> },
              { label: t('ledgerPending'), value: <span className="tabular-nums">{formatUsd(ledger.pendingCents, locale)}</span> },
            ]} />
          </Section>
        ) : null}

        <section aria-labelledby="tb-credits" className="grid gap-5">
          <div className="grid gap-1">
            <h2 id="tb-credits" className="text-lg font-semibold tracking-tight text-fg-primary">{t('creditsTitle')}</h2>
            <p className="text-sm text-fg-muted">{t('creditsIntro')}</p>
          </div>
          <Table>
            <TableHeader>
              <TableRow><TableHead>{t('colDate')}</TableHead><TableHead>{t('colKindCredit')}</TableHead><TableHead>{t('colUnits')}</TableHead><TableHead>{t('colSource')}</TableHead><TableHead>{t('lblNote')}</TableHead></TableRow>
            </TableHeader>
            <TableBody>
              {credits.length === 0 ? <TableEmpty colSpan={5}>{t('creditsEmpty')}</TableEmpty> : credits.map((c: CreditView) => (
                <TableRow key={c.id}>
                  <TableCell>{date(c.createdAt)}</TableCell>
                  <TableCell>{t(`kind${c.kind}`)}</TableCell>
                  <TableCell className="tabular-nums">{c.units}</TableCell>
                  <TableCell>{t(`source${c.source}`)}{c.reference ? <span className="block text-xs text-fg-muted">{c.reference}</span> : null}</TableCell>
                  <TableCell className="text-fg-muted">{c.note ?? '—'}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </section>

        <section aria-labelledby="tb-history" className="grid gap-5">
          <h2 id="tb-history" className="text-lg font-semibold tracking-tight text-fg-primary">{t('historyTitle')}</h2>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>{t('colPlan')}</TableHead><TableHead>{t('colPeriod')}</TableHead><TableHead>{t('lblSource')}</TableHead><TableHead>{t('colStatus')}</TableHead>
                <TableHead>{t('colFrom')}</TableHead><TableHead>{t('colUntil')}</TableHead><TableHead>{t('lblNote')}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {history.length === 0 ? <TableEmpty colSpan={7}>{t('historyEmpty')}</TableEmpty> : history.map((s) => (
                <TableRow key={s.id}>
                  <TableCell className="font-medium">{planName(s)}</TableCell>
                  <TableCell>{t(`period${s.period}`)}</TableCell>
                  <TableCell>{t(`source${s.source}`)}</TableCell>
                  <TableCell>{statusBadge(s.status)}</TableCell>
                  <TableCell>{date(s.effectiveFrom)}</TableCell>
                  <TableCell>{date(s.currentPeriodEnd)}</TableCell>
                  <TableCell className="text-fg-muted">{s.note ?? '—'}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </section>

        <section aria-labelledby="tb-payments" className="grid gap-5">
          <h2 id="tb-payments" className="text-lg font-semibold tracking-tight text-fg-primary">{t('paymentsTitle')}</h2>
          <Table>
            <TableHeader>
              <TableRow><TableHead>{t('colDate')}</TableHead><TableHead>{t('colPlan')}</TableHead><TableHead>{t('colAmount')}</TableHead><TableHead>{t('colStatus')}</TableHead></TableRow>
            </TableHeader>
            <TableBody>
              {payments.length === 0 ? <TableEmpty colSpan={4}>{t('paymentsEmptyTenant')}</TableEmpty> : payments.map((p: PaymentRow) => (
                <TableRow key={p.id}>
                  <TableCell>{date(p.paidAt)}</TableCell>
                  <TableCell className="font-mono text-xs">{p.planCode ?? '—'}</TableCell>
                  <TableCell className="tabular-nums">{formatUsd(p.amountCents, locale)}</TableCell>
                  <TableCell><Badge tone={p.status === 'REFUNDED' ? 'neutral' : 'success'} dot>{t(`payment${p.status}`)}</Badge></TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </section>
      </div>

      <Dialog open={granting} onOpenChange={setGranting}>
        {granting ? <GrantDialog tenantId={tenantId} plans={plans} onClose={() => setGranting(false)} /> : null}
      </Dialog>
      <Dialog open={crediting} onOpenChange={setCrediting}>
        {crediting ? <CreditDialog tenantId={tenantId} tenantName={tenant.name} onClose={() => setCrediting(false)} /> : null}
      </Dialog>
      <Dialog open={adjusting} onOpenChange={setAdjusting}>
        {adjusting ? <LedgerAdjustmentDialog tenantId={tenantId} tenantName={tenant.name} onClose={() => setAdjusting(false)} onAdjusted={setLedger} /> : null}
      </Dialog>
      <AlertDialog open={revoking} onOpenChange={setRevoking}>
        <AlertDialogContent tone="danger" title={t('revokeTitle')} description={t('revokeBody', { name: tenant.name })} confirmLabel={t('revokeConfirm')} cancelLabel={tc('cancel')}
          onConfirm={confirmRevoke} onError={onRevokeError} />
      </AlertDialog>
    </>
  );
}

function Section({ id, title, children }: { id: string; title: string; children: ReactNode }) {
  return (
    <section aria-labelledby={id}>
      <Card>
        <CardHeader><h2 id={id} className="text-lg font-semibold tracking-tight text-fg-primary">{title}</h2></CardHeader>
        <CardContent>{children}</CardContent>
      </Card>
    </section>
  );
}

const grantSchema = z.object({
  planCode: z.string().check(z.minLength(1, 'planRequired')),
  period: z.enum(['MONTHLY', 'ANNUAL']),
  periodEnd: z.string().check(
    z.minLength(1, 'endRequired'),
    z.refine((v) => { const iso = toIsoOrNull(v); return v === '' || (iso !== null && new Date(iso).getTime() > Date.now()); }, 'endPast'),
  ),
  note: z.string().check(z.trim(), z.maxLength(500)),
});
const GRANT_ERR = { planRequired: 'errPlanRequired', endRequired: 'errEndRequired', endPast: 'errEndPast' } as const;

function GrantDialog({ tenantId, plans, onClose }: { tenantId: string; plans: BillingPlanView[]; onClose: () => void }) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const grant = useGrantSubscription(tenantId);
  const grantable = plans.filter((p) => p.kind !== 'FREE' && p.active);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema: grantSchema, fallbackError: te('network'), defaultValues: { planCode: '', period: 'MONTHLY', periodEnd: '', note: '' },
    mutate: async (v) => {
      const periodEnd = toIsoOrNull(v.periodEnd);
      if (periodEnd === null) return;
      try {
        await grant.mutateAsync({ planCode: v.planCode, period: v.period, periodEnd, ...(v.note ? { note: v.note } : {}) });
      } catch (e) {
        if (!isApiError(e)) throw e;
        // Los fallos de PayPal (502/503) y de validación llegan con textos técnicos del backend: se explican en términos del flujo.
        const message = e.status === 404 ? t('errTenantGone') : e.status === 502 || (e.status === 503 && e.code !== 'SERVICE_BUSY') ? t('errPaypal') : e.status === 422 ? t('errGrant') : e.message || te('generic');
        throw new ApiError(e.status, e.code, message, e.fieldErrors, e.problem);
      }
    },
    onSuccess: () => {
      toast({ title: t('granted'), tone: 'success' });
      onClose();
    },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const planCode = watch('planCode');
  const period = watch('period');
  const selected = grantable.find((p) => p.code === planCode);
  const annualAllowed = selected ? selected.annualAllowed : true;
  const msg = (m?: string) => (m && m in GRANT_ERR ? t(GRANT_ERR[m as keyof typeof GRANT_ERR]) : m);

  return (
    <DialogContent title={t('grantTitle')} description={t('grantBody')} closeLabel={tc('close')}>
      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        <Alert tone="warning">{t('grantPaypalWarning')}</Alert>
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="gr-plan" label={t('lblPlan')} error={msg(errors.planCode?.message)}>
          <Select id="gr-plan" value={planCode} placeholder={t('planPlaceholder')}
            onValueChange={(v) => {
              setValue('planCode', v, { shouldDirty: true, shouldValidate: true });
              if (period === 'ANNUAL' && grantable.find((p) => p.code === v)?.annualAllowed === false) setValue('period', 'MONTHLY');
            }}
            options={grantable.map((p) => ({ value: p.code, label: `${p.name} (${p.code})` }))} />
        </Field>
        <Field htmlFor="gr-period" label={t('colPeriod')} help={annualAllowed ? undefined : t('annualNotAllowed')}>
          <Select id="gr-period" value={period} onValueChange={(v) => setValue('period', v === 'ANNUAL' ? 'ANNUAL' : 'MONTHLY', { shouldDirty: true })}
            options={[{ value: 'MONTHLY', label: t('periodMONTHLY') }, { value: 'ANNUAL', label: t('periodANNUAL'), disabled: !annualAllowed }]} />
        </Field>
        <Field htmlFor="gr-end" label={t('grantEnd')} help={t('grantEndHelp')} error={msg(errors.periodEnd?.message)} required requiredLabel={tc('required')}>
          <Input id="gr-end" type="datetime-local" {...register('periodEnd')} />
        </Field>
        <Field htmlFor="gr-note" label={t('grantNote')} help={t('grantNoteHelp')} error={errors.note?.message}>
          <Textarea id="gr-note" maxLength={500} {...register('note')} />
        </Field>
        <DialogFooter className="mt-0">
          <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending}>{t('grantSubmit')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}

const creditSchema = z.object({
  kind: z.enum(['AI', 'MEETING', 'RECORDING']),
  units: z.string().check(z.trim(), z.refine((v) => /^\d{1,7}$/.test(v) && Number(v) >= 1 && Number(v) <= 1_000_000, 'unitsInvalid')),
  note: z.string().check(z.trim(), z.maxLength(500)),
});

/** Regala créditos (consultas de IA, minutos de reunión o de grabación) que no caducan (ADR-0101). */
function CreditDialog({ tenantId, tenantName, onClose }: { tenantId: string; tenantName: string; onClose: () => void }) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const grant = useGrantCredits(tenantId);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema: creditSchema, fallbackError: te('network'), defaultValues: { kind: 'AI' as const, units: '', note: '' },
    mutate: async (v) => { await grant.mutateAsync({ kind: v.kind, units: Number(v.units), ...(v.note ? { note: v.note } : {}) }); },
    onSuccess: () => { toast({ title: t('creditGranted'), tone: 'success' }); onClose(); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const kind = watch('kind');
  return (
    <DialogContent title={t('creditGrantTitle', { name: tenantName })} description={t('creditsIntro')} closeLabel={tc('close')}>
      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="cr-kind" label={t('creditKind')}>
          <Select id="cr-kind" value={kind} onValueChange={(v) => setValue('kind', v === 'MEETING' ? 'MEETING' : v === 'RECORDING' ? 'RECORDING' : 'AI', { shouldDirty: true })}
            options={[{ value: 'AI', label: t('kindAI') }, { value: 'MEETING', label: t('kindMEETING') }, { value: 'RECORDING', label: t('kindRECORDING') }]} />
        </Field>
        <Field htmlFor="cr-units" label={t('creditUnits')} error={errors.units?.message === 'unitsInvalid' ? t('errUnits') : errors.units?.message} required requiredLabel={tc('required')}>
          <Input id="cr-units" type="number" inputMode="numeric" min={1} max={1_000_000} step={1} {...register('units')} />
        </Field>
        <Field htmlFor="cr-note" label={t('creditNote')} error={errors.note?.message}>
          <Textarea id="cr-note" maxLength={500} {...register('note')} />
        </Field>
        <DialogFooter className="mt-0">
          <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending}>{tc('save')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}
