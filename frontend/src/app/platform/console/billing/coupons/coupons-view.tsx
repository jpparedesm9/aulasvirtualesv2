'use client';
import { Copy, Send } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import * as z from 'zod/mini';
import {
  Alert, Badge, Button, Card, CardContent, CardHeader, CopyField, EmptyState, Field, IconButton, Input, Select, Switch, Table, TableBody, TableCell,
  TableHead, TableHeader, TableRow, Textarea, useToast,
} from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import type { BillingPlanView, CouponBatchResult, CouponView } from '@/lib/api/types';
import type { CouponBatchSendBody, CouponCreateBody } from '@/lib/platform-billing/api';
import { parseInteger } from '@/lib/platform-billing/format';
import { useCoupons, useCreateCoupon, useResendCoupon, useSendCoupons, useUpdateCoupon } from '@/lib/platform-billing/hooks';
import { toIsoOrNull } from '@/lib/utils/datetime';

const MAX_REDEMPTIONS = 100_000;
const schema = z.object({
  code: z.string().check(z.trim(), z.regex(/^([A-Za-z0-9]{8,24})?$/, 'codeInvalid')),
  planCode: z.string().check(z.minLength(1, 'planRequired')),
  period: z.enum(['MONTHLY', 'ANNUAL']),
  maxRedemptions: z.string().check(z.trim(), z.refine((v) => { const n = parseInteger(v, 1); return n !== null && n <= MAX_REDEMPTIONS; }, 'maxInvalid')),
  expiresAt: z.string().check(z.refine((v) => { const iso = toIsoOrNull(v); return v === '' || (iso !== null && new Date(iso).getTime() > Date.now()); }, 'expiresPast')),
  note: z.string().check(z.trim(), z.maxLength(500)),
  grantDays: z.string().check(z.trim(), z.refine((v) => v === '' || isDays(v), 'daysInvalid')),
});
const MAX_DAYS = 730;
const MAX_EMAILS = 200;
const isDays = (v: string) => { const n = parseInteger(v, 1); return n !== null && n <= MAX_DAYS; };
/** Correos separados por saltos de línea, comas o puntos y comas. */
export const splitEmails = (text: string) => text.split(/[\s,;]+/).map((e) => e.trim()).filter(Boolean);
const ERR = { codeInvalid: 'errCouponCode', planRequired: 'errPlanRequired', maxInvalid: 'errMaxRedemptions', expiresPast: 'errExpiresPast', daysInvalid: 'errDays', emailsRequired: 'errEmails', tooMany: 'errTooMany' } as const;
const DEFAULTS = { code: '', planCode: '', period: 'MONTHLY' as const, maxRedemptions: '1', expiresAt: '', note: '', grantDays: '' };

const sendSchema = z.object({
  emails: z.string().check(z.refine((v) => splitEmails(v).length > 0, 'emailsRequired'), z.refine((v) => splitEmails(v).length <= MAX_EMAILS, 'tooMany')),
  planCode: z.string().check(z.minLength(1, 'planRequired')),
  grantDays: z.string().check(z.trim(), z.refine(isDays, 'daysInvalid')),
  expiresAt: z.string().check(z.refine((v) => { const iso = toIsoOrNull(v); return v === '' || (iso !== null && new Date(iso).getTime() > Date.now()); }, 'expiresPast')),
  message: z.string().check(z.trim(), z.maxLength(1000)),
  note: z.string().check(z.trim(), z.maxLength(500)),
  locale: z.enum(['es', 'en']),
});
const SEND_DEFAULTS = { emails: '', planCode: '', grantDays: '30', expiresAt: '', message: '', note: '', locale: 'es' as const };

/**
 * Cupones de invitación por correo (ADR-0102): un código de un solo uso por destinatario, con la duración de la prueba en días. El resultado
 * se muestra en la propia tarjeta (enviados, fallidos, correos no válidos); los fallidos quedan en la lista para reenviarlos.
 */
function SendCouponsCard({ grantable }: { grantable: BillingPlanView[] }) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const send = useSendCoupons();
  const [result, setResult] = useState<CouponBatchResult | null>(null);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema: sendSchema, fallbackError: te('network'), defaultValues: SEND_DEFAULTS,
    mutate: async (v) => {
      const body: CouponBatchSendBody = { emails: splitEmails(v.emails), planCode: v.planCode, period: 'MONTHLY', grantDays: parseInteger(v.grantDays, 1) ?? 30, locale: v.locale };
      const expiresAt = toIsoOrNull(v.expiresAt);
      if (expiresAt) body.expiresAt = expiresAt;
      if (v.message) body.message = v.message;
      if (v.note) body.note = v.note;
      setResult(null);
      setResult(await send.mutateAsync(body));
    },
    onSuccess: () => { form.reset(SEND_DEFAULTS); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const planCode = watch('planCode');
  const localeValue = watch('locale');
  const msg = (m?: string) => (m && m in ERR ? t(ERR[m as keyof typeof ERR]) : m);
  return (
    <Card>
      <CardHeader>
        <h2 id="cp-send-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('sendTitle')}</h2>
        <p className="mt-2 text-sm text-fg-muted">{t('sendIntro')}</p>
      </CardHeader>
      <CardContent>
        <form aria-labelledby="cp-send-title" onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          {result ? (
            <Alert tone={result.sent === result.created && result.invalid.length === 0 ? 'success' : 'warning'} title={t('sendResultTitle')} onDismiss={() => setResult(null)} dismissLabel={tc('close')}>
              <p>{t('sendResultBody', { sent: result.sent, created: result.created })}</p>
              {result.failed.length ? <p className="mt-3">{t('sendFailed', { list: result.failed.join(', ') })}</p> : null}
              {result.invalid.length ? <p className="mt-3">{t('sendInvalid', { list: result.invalid.join(', ') })}</p> : null}
            </Alert>
          ) : null}
          <Field htmlFor="cp-emails" label={t('sendEmails')} help={t('sendEmailsHelp', { max: MAX_EMAILS })} error={msg(errors.emails?.message)}>
            <Textarea id="cp-emails" rows={6} spellCheck={false} autoCapitalize="none" className="font-mono text-sm" {...register('emails')} />
          </Field>
          <Field htmlFor="cp-send-plan" label={t('lblPlan')} error={msg(errors.planCode?.message)}>
            <Select id="cp-send-plan" value={planCode} placeholder={t('planPlaceholder')} onValueChange={(v) => setValue('planCode', v, { shouldDirty: true, shouldValidate: true })}
              options={grantable.map((p) => ({ value: p.code, label: `${p.name} (${p.code})` }))} />
          </Field>
          <Field htmlFor="cp-send-days" label={t('sendDays')} help={t('sendDaysHelp', { max: MAX_DAYS })} error={msg(errors.grantDays?.message)}>
            <Input id="cp-send-days" type="number" inputMode="numeric" min={1} max={MAX_DAYS} step={1} {...register('grantDays')} />
          </Field>
          <Field htmlFor="cp-send-expires" label={t('sendExpires')} help={t('sendExpiresHelp')} error={msg(errors.expiresAt?.message)}>
            <Input id="cp-send-expires" type="datetime-local" {...register('expiresAt')} />
          </Field>
          <Field htmlFor="cp-send-message" label={t('sendMessage')} help={t('sendMessageHelp')} error={errors.message?.message}>
            <Textarea id="cp-send-message" rows={4} maxLength={1000} {...register('message')} />
          </Field>
          <Field htmlFor="cp-send-locale" label={t('sendLocale')}>
            <Select id="cp-send-locale" value={localeValue} onValueChange={(v) => setValue('locale', v === 'en' ? 'en' : 'es', { shouldDirty: true })}
              options={[{ value: 'es', label: 'Español' }, { value: 'en', label: 'English' }]} />
          </Field>
          <Field htmlFor="cp-send-note" label={t('couponNote')} help={t('couponNoteHelp')} error={errors.note?.message}>
            <Input id="cp-send-note" maxLength={500} {...register('note')} />
          </Field>
          <div><Button type="submit" loading={pending}>{t('sendButton')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}

/** Cupones de plan: alta con código generado u opcional, copia del código y activación/desactivación (spec §9). */
export function CouponsView({ initialCoupons, plans }: { initialCoupons: CouponView[]; plans: BillingPlanView[] }) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const { toast } = useToast();
  const { data: coupons = initialCoupons } = useCoupons(initialCoupons);
  const create = useCreateCoupon();
  const update = useUpdateCoupon();
  const resend = useResendCoupon();
  const [created, setCreated] = useState<CouponView | null>(null);
  const [toggling, setToggling] = useState<string | null>(null);
  const [resending, setResending] = useState<string | null>(null);
  const [now] = useState(() => Date.now());
  const grantable = plans.filter((p) => p.kind !== 'FREE' && p.active);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'), defaultValues: DEFAULTS,
    mutate: async (v) => {
      const body: CouponCreateBody = { planCode: v.planCode, period: v.period, maxRedemptions: parseInteger(v.maxRedemptions, 1) ?? 1 };
      if (v.code) body.code = v.code.toUpperCase();
      const expiresAt = toIsoOrNull(v.expiresAt);
      if (expiresAt) body.expiresAt = expiresAt;
      if (v.note) body.note = v.note;
      const grantDays = parseInteger(v.grantDays, 1);
      if (grantDays !== null) body.grantDays = grantDays;
      setCreated(null);
      setCreated(await create.mutateAsync(body));
    },
    onSuccess: () => { form.reset(DEFAULTS); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const planCode = watch('planCode');
  const period = watch('period');
  const selected = grantable.find((p) => p.code === planCode);
  const annualAllowed = selected ? selected.annualAllowed : true;
  const msg = (m?: string) => (m && m in ERR ? t(ERR[m as keyof typeof ERR]) : m);

  const toggle = async (c: CouponView, active: boolean) => {
    setToggling(c.id);
    try {
      await update.mutateAsync({ id: c.id, body: { active } });
      toast({ title: active ? t('couponActivated') : t('couponDeactivated'), tone: 'success' });
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    } finally {
      setToggling(null);
    }
  };
  const resendTo = async (c: CouponView) => {
    setResending(c.id);
    try {
      await resend.mutateAsync({ id: c.id, body: {} });
      toast({ title: t('resent'), tone: 'success' });
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    } finally {
      setResending(null);
    }
  };
  const duration = (c: CouponView) => (c.grantDays !== null ? t('days', { n: c.grantDays }) : t(`period${c.period}`));
  const copy = async (code: string) => {
    try {
      await navigator.clipboard.writeText(code);
      toast({ title: t('codeCopied'), tone: 'success' });
    } catch {
      toast({ title: te('generic'), tone: 'danger' });
    }
  };

  return (
    <div className="grid gap-9">
      <Card>
        <CardHeader><h2 id="cp-create-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('couponNewTitle')}</h2></CardHeader>
        <CardContent>
          <form aria-labelledby="cp-create-title" onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
            {formError ? <Alert tone="danger">{formError}</Alert> : null}
            {created ? (
              <Alert tone="success" title={t('couponCreated')} onDismiss={() => setCreated(null)} dismissLabel={tc('close')}>
                <p className="mb-5">{t('couponCreatedBody')}</p>
                <CopyField label={t('couponCodeLabel')} value={created.code} copyLabel={tc('copy')} copiedLabel={tc('copied')} />
              </Alert>
            ) : null}
            <Field htmlFor="cp-code" label={t('couponCode')} help={t('couponCodeHelp')} error={msg(errors.code?.message)}>
              <Input id="cp-code" autoComplete="off" autoCapitalize="characters" spellCheck={false} className="font-mono" {...register('code')} />
            </Field>
            <Field htmlFor="cp-plan" label={t('lblPlan')} error={msg(errors.planCode?.message)}>
              <Select id="cp-plan" value={planCode} placeholder={t('planPlaceholder')}
                onValueChange={(v) => {
                  setValue('planCode', v, { shouldDirty: true, shouldValidate: true });
                  if (period === 'ANNUAL' && grantable.find((p) => p.code === v)?.annualAllowed === false) setValue('period', 'MONTHLY');
                }}
                options={grantable.map((p) => ({ value: p.code, label: `${p.name} (${p.code})` }))} />
            </Field>
            <Field htmlFor="cp-period" label={t('colPeriod')} help={annualAllowed ? undefined : t('annualNotAllowed')}>
              <Select id="cp-period" value={period} onValueChange={(v) => setValue('period', v === 'ANNUAL' ? 'ANNUAL' : 'MONTHLY', { shouldDirty: true })}
                options={[{ value: 'MONTHLY', label: t('periodMONTHLY') }, { value: 'ANNUAL', label: t('periodANNUAL'), disabled: !annualAllowed }]} />
            </Field>
            <Field htmlFor="cp-max" label={t('couponMax')} help={t('couponMaxHelp')} error={msg(errors.maxRedemptions?.message)}>
              <Input id="cp-max" type="number" inputMode="numeric" min={1} max={MAX_REDEMPTIONS} step={1} {...register('maxRedemptions')} />
            </Field>
            <Field htmlFor="cp-expires" label={t('couponExpires')} help={t('couponExpiresHelp')} error={msg(errors.expiresAt?.message)}>
              <Input id="cp-expires" type="datetime-local" {...register('expiresAt')} />
            </Field>
            <Field htmlFor="cp-days" label={t('couponDays')} help={t('couponDaysHelp')} error={msg(errors.grantDays?.message)}>
              <Input id="cp-days" type="number" inputMode="numeric" min={1} max={MAX_DAYS} step={1} {...register('grantDays')} />
            </Field>
            <Field htmlFor="cp-note" label={t('couponNote')} help={t('couponNoteHelp')} error={errors.note?.message}>
              <Textarea id="cp-note" maxLength={500} {...register('note')} />
            </Field>
            <div><Button type="submit" loading={pending}>{t('couponCreate')}</Button></div>
          </form>
        </CardContent>
      </Card>

      <SendCouponsCard grantable={grantable} />

      <section aria-labelledby="cp-list-title" className="grid gap-5">
        <h2 id="cp-list-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('couponListTitle')}</h2>
        {coupons.length === 0 ? <EmptyState title={t('couponsEmpty')} description={t('couponsEmptyBody')} /> : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>{t('colCode')}</TableHead><TableHead>{t('colRecipient')}</TableHead><TableHead>{t('colPlan')}</TableHead><TableHead>{t('colDuration')}</TableHead>
                <TableHead>{t('colRedemptions')}</TableHead><TableHead>{t('colExpires')}</TableHead><TableHead>{t('colActive')}</TableHead><TableHead>{t('lblNote')}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {coupons.map((c) => {
                const expired = c.expiresAt !== null && new Date(c.expiresAt).getTime() < now;
                return (
                  <TableRow key={c.id}>
                    <TableCell>
                      <span className="inline-flex items-center gap-3">
                        <code className="font-mono text-xs text-fg-primary">{c.code}</code>
                        <IconButton label={t('copyCode', { code: c.code })} variant="ghost" size="sm" onClick={() => void copy(c.code)}><Copy className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                      </span>
                    </TableCell>
                    <TableCell>
                      {c.recipientEmail ? (
                        <span className="inline-flex flex-wrap items-center gap-3">
                          <span className="text-sm">{c.recipientEmail}</span>
                          {c.redeemedCount >= c.maxRedemptions
                            ? <Badge tone="success" size="sm">{t('redeemed')}</Badge>
                            : c.sentAt ? <Badge tone="neutral" size="sm">{t('sentOn', { date: f.dateTime(new Date(c.sentAt), { dateStyle: 'medium' }) })}</Badge> : <Badge tone="warning" size="sm">{t('notSent')}</Badge>}
                          {c.active && c.redeemedCount < c.maxRedemptions
                            ? <IconButton label={t('resend', { email: c.recipientEmail })} variant="ghost" size="sm" disabled={resending === c.id} onClick={() => void resendTo(c)}><Send className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                            : null}
                        </span>
                      ) : <span className="text-fg-muted">—</span>}
                    </TableCell>
                    <TableCell className="font-mono text-xs">{c.planCode ?? '—'}</TableCell>
                    <TableCell>{duration(c)}</TableCell>
                    <TableCell className="tabular-nums">{`${c.redeemedCount}/${c.maxRedemptions}`}</TableCell>
                    <TableCell>
                      {c.expiresAt ? f.dateTime(new Date(c.expiresAt), { dateStyle: 'medium' }) : t('noExpiry')}
                      {expired ? <> <Badge tone="warning" size="sm">{t('expired')}</Badge></> : null}
                    </TableCell>
                    <TableCell>
                      <Switch id={`cp-active-${c.id}`} checked={c.active} disabled={toggling === c.id} onCheckedChange={(on) => void toggle(c, on)}
                        label={<><span className="sr-only">{c.code}: </span>{c.active ? t('active') : t('inactive')}</>} />
                    </TableCell>
                    <TableCell className="text-fg-muted">{c.note ?? '—'}</TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        )}
      </section>
    </div>
  );
}
