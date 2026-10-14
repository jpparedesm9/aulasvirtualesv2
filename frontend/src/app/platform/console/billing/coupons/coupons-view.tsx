'use client';
import { Copy } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import * as z from 'zod/mini';
import {
  Alert, Badge, Button, Card, CardContent, CardHeader, CopyField, EmptyState, Field, IconButton, Input, Select, Switch, Table, TableBody, TableCell,
  TableHead, TableHeader, TableRow, Textarea, useToast,
} from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import type { BillingPlanView, CouponView } from '@/lib/api/types';
import type { CouponCreateBody } from '@/lib/platform-billing/api';
import { parseInteger } from '@/lib/platform-billing/format';
import { useCoupons, useCreateCoupon, useUpdateCoupon } from '@/lib/platform-billing/hooks';
import { toIsoOrNull } from '@/lib/utils/datetime';

const MAX_REDEMPTIONS = 100_000;
const schema = z.object({
  code: z.string().check(z.trim(), z.regex(/^([A-Za-z0-9]{8,24})?$/, 'codeInvalid')),
  planCode: z.string().check(z.minLength(1, 'planRequired')),
  period: z.enum(['MONTHLY', 'ANNUAL']),
  maxRedemptions: z.string().check(z.trim(), z.refine((v) => { const n = parseInteger(v, 1); return n !== null && n <= MAX_REDEMPTIONS; }, 'maxInvalid')),
  expiresAt: z.string().check(z.refine((v) => { const iso = toIsoOrNull(v); return v === '' || (iso !== null && new Date(iso).getTime() > Date.now()); }, 'expiresPast')),
  note: z.string().check(z.trim(), z.maxLength(500)),
});
const ERR = { codeInvalid: 'errCouponCode', planRequired: 'errPlanRequired', maxInvalid: 'errMaxRedemptions', expiresPast: 'errExpiresPast' } as const;
const DEFAULTS = { code: '', planCode: '', period: 'MONTHLY' as const, maxRedemptions: '1', expiresAt: '', note: '' };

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
  const [created, setCreated] = useState<CouponView | null>(null);
  const [toggling, setToggling] = useState<string | null>(null);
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
            <Field htmlFor="cp-note" label={t('couponNote')} help={t('couponNoteHelp')} error={errors.note?.message}>
              <Textarea id="cp-note" maxLength={500} {...register('note')} />
            </Field>
            <div><Button type="submit" loading={pending}>{t('couponCreate')}</Button></div>
          </form>
        </CardContent>
      </Card>

      <section aria-labelledby="cp-list-title" className="grid gap-5">
        <h2 id="cp-list-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('couponListTitle')}</h2>
        {coupons.length === 0 ? <EmptyState title={t('couponsEmpty')} description={t('couponsEmptyBody')} /> : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>{t('colCode')}</TableHead><TableHead>{t('colPlan')}</TableHead><TableHead>{t('colPeriod')}</TableHead><TableHead>{t('colRedemptions')}</TableHead>
                <TableHead>{t('colExpires')}</TableHead><TableHead>{t('colActive')}</TableHead><TableHead>{t('lblNote')}</TableHead>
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
                    <TableCell className="font-mono text-xs">{c.planCode ?? '—'}</TableCell>
                    <TableCell>{t(`period${c.period}`)}</TableCell>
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
