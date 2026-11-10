'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useMemo, useRef, useState } from 'react';
import * as z from 'zod/mini';
import {
  Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, Dialog, DialogContent, DialogFooter, EmptyState, Field, FormMessage, Input,
  Select, Switch, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Textarea, useToast,
} from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { BillingPlanView, BillingSettingsView } from '@/lib/api/types';
import type { PlanCreateBody, PlanQuotaField, PlanUpdateBody, SettingsUpdateBody } from '@/lib/platform-billing/api';
import { centsToUsd, parseInteger, usdToCents } from '@/lib/platform-billing/format';
import { useBillingSettings, useCreatePlan, usePlans, useUpdatePlan, useUpdateSettings } from '@/lib/platform-billing/hooks';
import { formatUsd } from '@/lib/billing/money';

const CODE_RE = /^[A-Z][A-Z0-9_]{1,31}$/;
/** Mensajes de validación (claves de `platformBilling`): el esquema devuelve la clave y la vista la traduce. */
const ERR = {
  required: 'errRequired', codeInvalid: 'errCode', maxUsersInvalid: 'errMaxUsers', priceInvalid: 'errPrice', sortInvalid: 'errSort',
  pctInvalid: 'errPct', daysInvalid: 'errDays', holdDaysInvalid: 'errHoldDays', feeInvalid: 'errFee', urlInvalid: 'errUrl', minInvalid: 'errWithdrawalMin', emailInvalid: 'errEmail',
  quotaInvalid: 'errQuota', monthsInvalid: 'errMonths',
} as const;
/** Cupos del plan (v2): texto del formulario → entero ≥ 0, o vacío = sin límite. */
const QUOTA_FIELDS = ['aiCallsMonth', 'meetingMinutesMonth', 'recordingMinutesMonth', 'transcriptionMinutesMonth', 'videoGb', 'commissionPct'] as const satisfies readonly PlanQuotaField[];
const isQuota = (v: string) => v === '' || parseInteger(v, 0) !== null;
type ErrKey = keyof typeof ERR;
const isErrKey = (m: string | undefined): m is ErrKey => m !== undefined && m in ERR;

function buildPlanSchema(create: boolean) {
  return z.object({
    code: z.string().check(z.trim()),
    name: z.string().check(z.trim(), z.minLength(1, 'required'), z.maxLength(80)),
    kind: z.enum(['FREE', 'TIERED', 'COMMUNITY']),
    maxUsers: z.string().check(z.trim()),
    monthlyPrice: z.string().check(z.trim()),
    annualAllowed: z.boolean(),
    active: z.boolean(),
    sortOrder: z.string().check(z.trim()),
    description: z.string().check(z.trim(), z.maxLength(500)),
    aiCallsMonth: z.string().check(z.trim(), z.refine(isQuota, 'quotaInvalid')),
    meetingMinutesMonth: z.string().check(z.trim(), z.refine(isQuota, 'quotaInvalid')),
    recordingMinutesMonth: z.string().check(z.trim(), z.refine(isQuota, 'quotaInvalid')),
    transcriptionMinutesMonth: z.string().check(z.trim(), z.refine(isQuota, 'quotaInvalid')),
    videoGb: z.string().check(z.trim(), z.refine(isQuota, 'quotaInvalid')),
    commissionPct: z.string().check(z.trim(), z.refine((v) => v === '' || (parseInteger(v, 0) !== null && Number(v) <= 50), 'feeInvalid')),
    customDomain: z.boolean(),
  }).check(
    z.refine((v) => !create || CODE_RE.test(v.code), { path: ['code'], error: 'codeInvalid' }),
    // TIERED necesita tope; en FREE puede venir vacío (sin tope) y en COMMUNITY no se envía.
    z.refine((v) => v.kind === 'COMMUNITY' || (v.kind === 'FREE' && v.maxUsers === '') || parseInteger(v.maxUsers, 1) !== null, { path: ['maxUsers'], error: 'maxUsersInvalid' }),
    z.refine((v) => v.kind === 'FREE' || usdToCents(v.monthlyPrice) !== null, { path: ['monthlyPrice'], error: 'priceInvalid' }),
    z.refine((v) => v.sortOrder === '' || parseInteger(v.sortOrder, 0) !== null, { path: ['sortOrder'], error: 'sortInvalid' }),
  );
}

/** Listado de planes con edición, alta y los ajustes generales de cobros (spec §6.6). */
export function PlansView({ initialPlans, initialSettings }: { initialPlans: BillingPlanView[]; initialSettings: BillingSettingsView }) {
  const t = useTranslations('platformBilling');
  const locale = useLocale();
  const { data: plans = initialPlans } = usePlans(initialPlans);
  const { data: settings = initialSettings } = useBillingSettings(initialSettings);
  const [editing, setEditing] = useState<BillingPlanView | 'new' | null>(null);

  const paypalState = (p: BillingPlanView) => {
    if (p.kind === 'FREE') return null;
    return p.paypalMonthlyReady && (!p.annualAllowed || p.paypalAnnualReady);
  };

  return (
    <div className="grid gap-9">
      <section aria-labelledby="plans-title" className="grid gap-6">
        <div className="flex flex-wrap items-center justify-between gap-4">
          <h2 id="plans-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('plansTitle')}</h2>
          <Button onClick={() => setEditing('new')}>{t('newPlan')}</Button>
        </div>
        {plans.length === 0 ? <EmptyState title={t('plansEmpty')} /> : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>{t('colCode')}</TableHead>
                <TableHead>{t('colName')}</TableHead>
                <TableHead>{t('colKind')}</TableHead>
                <TableHead>{t('colUsers')}</TableHead>
                <TableHead>{t('colQuotas')}</TableHead>
                <TableHead>{t('colMonthly')}</TableHead>
                <TableHead>{t('colAnnual')}</TableHead>
                <TableHead>{t('colActive')}</TableHead>
                <TableHead>{t('colPaypal')}</TableHead>
                <TableHead><span className="sr-only">{t('colActions')}</span></TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {plans.map((p) => {
                const ready = paypalState(p);
                return (
                  <TableRow key={p.id}>
                    <TableCell className="font-mono text-xs">{p.code}</TableCell>
                    <TableCell className="font-medium">{p.name}</TableCell>
                    <TableCell>{t(`kind${p.kind}`)}</TableCell>
                    <TableCell className="tabular-nums">{p.maxUsers ?? t('unlimited')}</TableCell>
                    <TableCell className="text-xs text-fg-muted tabular-nums">{t('quotaSummary', { ai: p.aiCallsMonth ?? t('noLimit'), meet: p.meetingMinutesMonth ?? t('noLimit'), video: p.videoGb === null ? t('noLimit') : `${p.videoGb} GB` })}</TableCell>
                    <TableCell className="tabular-nums">{formatUsd(p.monthlyPriceCents, locale)}</TableCell>
                    <TableCell className="tabular-nums">{p.annualAllowed ? formatUsd(p.annualPriceCents, locale) : t('annualOff')}</TableCell>
                    <TableCell><Badge tone={p.active ? 'success' : 'neutral'} dot>{p.active ? t('active') : t('inactive')}</Badge></TableCell>
                    <TableCell>
                      {ready === null ? <span aria-hidden>—</span> : <Badge tone={ready ? 'success' : 'warning'}>{ready ? t('paypalReady') : t('paypalPending')}</Badge>}
                      {ready === null ? <span className="sr-only">{t('paypalNotApplicable')}</span> : null}
                    </TableCell>
                    <TableCell className="text-right">
                      <Button variant="secondary" size="sm" onClick={() => setEditing(p)}>{t('edit')}<span className="sr-only"> {p.code}</span></Button>
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        )}
      </section>

      <SettingsCard settings={settings} />

      <Dialog open={editing !== null} onOpenChange={(o) => { if (!o) setEditing(null); }}>
        {editing ? <PlanDialog key={editing === 'new' ? 'new' : editing.id} plan={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
      </Dialog>
    </div>
  );
}

function PlanDialog({ plan, onClose }: { plan: BillingPlanView | null; onClose: () => void }) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const locale = useLocale();
  const { toast } = useToast();
  const create = useCreatePlan();
  const update = useUpdatePlan();
  const priceChanged = useRef(false);
  const noChanges = useRef(false);
  const schema = useMemo(() => buildPlanSchema(plan === null), [plan]);
  const free = plan?.kind === 'FREE';

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      code: plan?.code ?? '', name: plan?.name ?? '', kind: plan?.kind ?? 'TIERED', maxUsers: plan?.maxUsers != null ? String(plan.maxUsers) : '',
      monthlyPrice: centsToUsd(plan?.monthlyPriceCents ?? 0), annualAllowed: plan?.annualAllowed ?? true, active: plan?.active ?? true,
      sortOrder: plan ? String(plan.sortOrder) : '', description: plan?.description ?? '',
      aiCallsMonth: plan?.aiCallsMonth != null ? String(plan.aiCallsMonth) : '', meetingMinutesMonth: plan?.meetingMinutesMonth != null ? String(plan.meetingMinutesMonth) : '',
      recordingMinutesMonth: plan?.recordingMinutesMonth != null ? String(plan.recordingMinutesMonth) : '', transcriptionMinutesMonth: plan?.transcriptionMinutesMonth != null ? String(plan.transcriptionMinutesMonth) : '',
      videoGb: plan?.videoGb != null ? String(plan.videoGb) : '', commissionPct: plan?.commissionPct != null ? String(plan.commissionPct) : '', customDomain: plan?.customDomain ?? false,
    },
    mutate: async (v) => {
      priceChanged.current = false;
      noChanges.current = false;
      const cents = usdToCents(v.monthlyPrice) ?? 0;
      const maxUsers = parseInteger(v.maxUsers, 1);
      const sortOrder = v.sortOrder === '' ? null : parseInteger(v.sortOrder, 0);
      const quotaOf = (f: PlanQuotaField) => (v[f] === '' ? null : parseInteger(v[f], 0));
      try {
        if (plan === null) {
          const body: PlanCreateBody = { code: v.code, name: v.name, kind: v.kind === 'COMMUNITY' ? 'COMMUNITY' : 'TIERED', monthlyPriceCents: cents, annualAllowed: v.annualAllowed, active: v.active, customDomain: v.customDomain };
          if (v.kind !== 'COMMUNITY' && maxUsers !== null) body.maxUsers = maxUsers;
          if (sortOrder !== null) body.sortOrder = sortOrder;
          if (v.description) body.description = v.description;
          for (const f of QUOTA_FIELDS) { const q = quotaOf(f); if (q !== null) body[f] = q; }
          await create.mutateAsync(body);
          return;
        }
        // Solo viaja lo que cambió: el backend conserva lo omitido y un precio reenviado reiniciaría los planes de PayPal sin necesidad.
        const body: PlanUpdateBody = {};
        if (v.name !== plan.name) body.name = v.name;
        if (plan.kind !== 'COMMUNITY' && maxUsers !== null && maxUsers !== plan.maxUsers) body.maxUsers = maxUsers;
        if (!free && cents !== plan.monthlyPriceCents) body.monthlyPriceCents = cents;
        if (!free && v.annualAllowed !== plan.annualAllowed) body.annualAllowed = v.annualAllowed;
        if (!free && v.active !== plan.active) body.active = v.active;
        if (sortOrder !== null && sortOrder !== plan.sortOrder) body.sortOrder = sortOrder;
        if (v.description !== (plan.description ?? '')) body.description = v.description;
        if (v.customDomain !== plan.customDomain) body.customDomain = v.customDomain;
        // Cupos: un valor nuevo viaja en su campo; vaciar un cupo que tenía límite viaja en `unlimited`.
        const unlimited: PlanQuotaField[] = [];
        for (const f of QUOTA_FIELDS) {
          const q = quotaOf(f);
          if (q === null) { if (plan[f] !== null) unlimited.push(f); } else if (q !== plan[f]) body[f] = q;
        }
        if (unlimited.length) body.unlimited = unlimited;
        if (Object.keys(body).length === 0) { noChanges.current = true; return; }
        priceChanged.current = body.monthlyPriceCents !== undefined;
        await update.mutateAsync({ id: plan.id, body });
      } catch (e) {
        if (isApiError(e) && e.status === 409) throw new ApiError(e.status, e.code, e.message || t('errPlanConflict'), e.fieldErrors, e.problem);
        throw e;
      }
    },
    onSuccess: () => {
      if (!noChanges.current) toast({ title: plan === null ? t('planCreated') : priceChanged.current ? t('planSavedPrice') : t('planSaved'), tone: 'success' });
      onClose();
    },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const kind = watch('kind');
  const msg = (m?: string) => (isErrKey(m) ? t(ERR[m]) : m === 'required' ? t('errRequired') : m);
  const showUsers = kind !== 'COMMUNITY';

  return (
    <DialogContent title={plan ? t('editPlanTitle', { code: plan.code }) : t('newPlanTitle')} description={plan ? t('editPlanBody') : t('newPlanBody')} closeLabel={tc('close')}>
      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        {plan === null ? (
          <>
            <Field htmlFor="bp-code" label={t('fieldCode')} help={t('fieldCodeHelp')} error={msg(errors.code?.message)} required requiredLabel={tc('required')}>
              <Input id="bp-code" autoComplete="off" autoCapitalize="characters" spellCheck={false} className="font-mono" {...register('code')} />
            </Field>
            <Field htmlFor="bp-kind" label={t('fieldKind')} help={t('fieldKindHelp')}>
              <Select id="bp-kind" value={kind} onValueChange={(v) => setValue('kind', v === 'COMMUNITY' ? 'COMMUNITY' : 'TIERED', { shouldDirty: true })}
                options={[{ value: 'TIERED', label: t('kindTIERED') }, { value: 'COMMUNITY', label: t('kindCOMMUNITY') }]} />
            </Field>
          </>
        ) : null}
        <Field htmlFor="bp-name" label={t('fieldName')} error={msg(errors.name?.message)} required requiredLabel={tc('required')}>
          <Input id="bp-name" autoComplete="off" {...register('name')} />
        </Field>
        {showUsers ? (
          <Field htmlFor="bp-maxUsers" label={t('fieldMaxActiveUsers')} help={t('fieldMaxActiveUsersHelp')} error={msg(errors.maxUsers?.message)} required requiredLabel={tc('required')}>
            <Input id="bp-maxUsers" type="number" inputMode="numeric" min={1} step={1} {...register('maxUsers')} />
          </Field>
        ) : null}
        <Field htmlFor="bp-price" label={t('fieldMonthly')} error={msg(errors.monthlyPrice?.message)} required={!free} requiredLabel={tc('required')}
          help={free ? t('fieldMonthlyFree') : t('fieldMonthlyHelp')}>
          <Input id="bp-price" inputMode="decimal" autoComplete="off" disabled={free} {...register('monthlyPrice')} />
        </Field>
        {plan && !free ? (
          <Field htmlFor="bp-annual" label={t('fieldAnnual')} help={t('fieldAnnualHelp')}>
            <Input id="bp-annual" readOnly value={formatUsd(plan.annualPriceCents, locale)} />
          </Field>
        ) : null}
        {!free ? (
          <div className="grid gap-5">
            <Switch id="bp-annualAllowed" label={t('fieldAnnualAllowed')} checked={watch('annualAllowed')} onCheckedChange={(on) => setValue('annualAllowed', on, { shouldDirty: true })} />
            <Switch id="bp-active" label={t('fieldActive')} checked={watch('active')} onCheckedChange={(on) => setValue('active', on, { shouldDirty: true })} />
          </div>
        ) : <FormMessage>{t('fieldFreeFixed')}</FormMessage>}
        <Field htmlFor="bp-sort" label={t('fieldSort')} help={t('fieldSortHelp')} error={msg(errors.sortOrder?.message)}>
          <Input id="bp-sort" type="number" inputMode="numeric" min={0} step={1} {...register('sortOrder')} />
        </Field>
        <Field htmlFor="bp-description" label={t('fieldDescription')} error={msg(errors.description?.message)}>
          <Textarea id="bp-description" maxLength={500} {...register('description')} />
        </Field>
        <fieldset className="grid gap-5 rounded-lg border border-border-subtle p-5">
          <legend className="px-1 text-sm font-semibold text-fg-primary">{t('quotasTitle')}</legend>
          <p className="text-xs text-fg-muted">{t('quotasHelp')}</p>
          <div className="grid gap-5 sm:grid-cols-2">
            <Field htmlFor="bp-ai" label={t('fieldAiCalls')} error={msg(errors.aiCallsMonth?.message)}><Input id="bp-ai" type="number" inputMode="numeric" min={0} step={1} {...register('aiCallsMonth')} /></Field>
            <Field htmlFor="bp-meet" label={t('fieldMeetingMinutes')} error={msg(errors.meetingMinutesMonth?.message)}><Input id="bp-meet" type="number" inputMode="numeric" min={0} step={1} {...register('meetingMinutesMonth')} /></Field>
            <Field htmlFor="bp-rec" label={t('fieldRecordingMinutes')} error={msg(errors.recordingMinutesMonth?.message)}><Input id="bp-rec" type="number" inputMode="numeric" min={0} step={1} {...register('recordingMinutesMonth')} /></Field>
            <Field htmlFor="bp-trans" label={t('fieldTranscriptionMinutes')} error={msg(errors.transcriptionMinutesMonth?.message)}><Input id="bp-trans" type="number" inputMode="numeric" min={0} step={1} {...register('transcriptionMinutesMonth')} /></Field>
            <Field htmlFor="bp-video" label={t('fieldVideoGb')} error={msg(errors.videoGb?.message)}><Input id="bp-video" type="number" inputMode="numeric" min={0} step={1} {...register('videoGb')} /></Field>
            <Field htmlFor="bp-fee" label={t('fieldCommission')} help={t('fieldCommissionHelp')} error={msg(errors.commissionPct?.message)}><Input id="bp-fee" type="number" inputMode="numeric" min={0} max={50} step={1} {...register('commissionPct')} /></Field>
          </div>
          {free ? null : <Switch id="bp-domain" label={t('fieldCustomDomain')} checked={watch('customDomain')} onCheckedChange={(on) => setValue('customDomain', on, { shouldDirty: true })} />}
        </fieldset>
        <DialogFooter className="mt-0">
          <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
          <Button type="submit" loading={pending}>{tc('save')}</Button>
        </DialogFooter>
      </form>
    </DialogContent>
  );
}

/** Correo simple: sin nombre ni ángulos (el backend lo valida de nuevo). */
const EMAIL_RE = /^[^\s@<>]+@[^\s@<>]+\.[A-Za-z]{2,}$/;

const settingsSchema = z.object({
  annualFreeMonths: z.string().check(z.trim()),
  graceDays: z.string().check(z.trim()),
  salesContactUrl: z.string().check(z.trim(), z.maxLength(300)),
  withdrawalCommissionPct: z.string().check(z.trim()),
  withdrawalMinUsd: z.string().check(z.trim()),
  contactEmail: z.string().check(z.trim(), z.maxLength(254)),
  holdDays: z.string().check(z.trim()),
}).check(
  z.refine((v) => { const n = parseInteger(v.annualFreeMonths); return n !== null && n <= 6; }, { path: ['annualFreeMonths'], error: 'monthsInvalid' }),
  z.refine((v) => { const n = parseInteger(v.graceDays); return n !== null && n <= 30; }, { path: ['graceDays'], error: 'daysInvalid' }),
  z.refine((v) => v.salesContactUrl === '' || /^(https:\/\/|mailto:)\S+$/i.test(v.salesContactUrl), { path: ['salesContactUrl'], error: 'urlInvalid' }),
  z.refine((v) => { const n = parseInteger(v.withdrawalCommissionPct); return n !== null && n <= 50; }, { path: ['withdrawalCommissionPct'], error: 'feeInvalid' }),
  z.refine((v) => { const c = usdToCents(v.withdrawalMinUsd); return c !== null && c >= 100 && c <= 10_000_000; }, { path: ['withdrawalMinUsd'], error: 'minInvalid' }),
  z.refine((v) => v.contactEmail === '' || EMAIL_RE.test(v.contactEmail), { path: ['contactEmail'], error: 'emailInvalid' }),
  z.refine((v) => { const n = parseInteger(v.holdDays); return n !== null && n <= 180; }, { path: ['holdDays'], error: 'holdDaysInvalid' }),
);

const settingsDefaults = (s: BillingSettingsView) => ({
  annualFreeMonths: String(s.annualFreeMonths), graceDays: String(s.graceDays), salesContactUrl: s.salesContactUrl ?? '',
  withdrawalCommissionPct: String(s.withdrawalCommissionPct), withdrawalMinUsd: centsToUsd(s.withdrawalMinCents), contactEmail: s.contactEmail ?? '',
  holdDays: String(s.holdDays),
});

/** Ajustes generales de cobros. Solo viaja lo que cambió; el backend conserva lo omitido. */
function SettingsCard({ settings }: { settings: BillingSettingsView }) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const save = useUpdateSettings();
  const discountChanged = useRef(false);
  const noChanges = useRef(false);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema: settingsSchema, fallbackError: te('network'), defaultValues: settingsDefaults(settings),
    mutate: async (v) => {
      discountChanged.current = false;
      noChanges.current = false;
      const body: SettingsUpdateBody = {};
      const months = parseInteger(v.annualFreeMonths) ?? settings.annualFreeMonths;
      const grace = parseInteger(v.graceDays) ?? settings.graceDays;
      const fee = parseInteger(v.withdrawalCommissionPct) ?? settings.withdrawalCommissionPct;
      const min = usdToCents(v.withdrawalMinUsd) ?? settings.withdrawalMinCents;
      const hold = parseInteger(v.holdDays) ?? settings.holdDays;
      if (months !== settings.annualFreeMonths) body.annualFreeMonths = months;
      if (grace !== settings.graceDays) body.graceDays = grace;
      if (v.salesContactUrl !== (settings.salesContactUrl ?? '')) body.salesContactUrl = v.salesContactUrl;
      if (fee !== settings.withdrawalCommissionPct) body.withdrawalCommissionPct = fee;
      if (min !== settings.withdrawalMinCents) body.withdrawalMinCents = min;
      if (v.contactEmail !== (settings.contactEmail ?? '')) body.contactEmail = v.contactEmail;
      if (hold !== settings.holdDays) body.holdDays = hold;
      if (Object.keys(body).length === 0) { noChanges.current = true; return; }
      discountChanged.current = body.annualFreeMonths !== undefined;
      const saved = await save.mutateAsync(body);
      form.reset(settingsDefaults(saved));
    },
    onSuccess: () => {
      if (noChanges.current) return;
      toast({ title: discountChanged.current ? t('settingsSavedDiscount') : t('settingsSaved'), tone: 'success' });
    },
  });
  const { register, formState: { errors } } = form;
  const msg = (m?: string) => (isErrKey(m) ? t(ERR[m]) : m);

  return (
    <Card>
      <CardHeader><h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('settingsTitle')}</h2><CardDescription>{t('settingsDescription')}</CardDescription></CardHeader>
      <CardContent>
        <form onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
          {formError ? <Alert tone="danger">{formError}</Alert> : null}
          <Field htmlFor="bs-months" label={t('annualFreeMonths')} help={t('annualFreeMonthsHelp')} error={msg(errors.annualFreeMonths?.message)}>
            <Input id="bs-months" type="number" inputMode="numeric" min={0} max={6} step={1} {...register('annualFreeMonths')} />
          </Field>
          <Field htmlFor="bs-grace" label={t('graceDays')} help={t('graceDaysHelp')} error={msg(errors.graceDays?.message)}>
            <Input id="bs-grace" type="number" inputMode="numeric" min={0} max={30} step={1} {...register('graceDays')} />
          </Field>
          <Field htmlFor="bs-hold" label={t('holdDays')} help={t('holdDaysHelp')} error={msg(errors.holdDays?.message)}>
            <Input id="bs-hold" type="number" inputMode="numeric" min={0} max={180} step={1} {...register('holdDays')} />
          </Field>
          <Field htmlFor="bs-sales" label={t('salesContactUrl')} help={t('salesContactHelp')} error={msg(errors.salesContactUrl?.message)}>
            <Input id="bs-sales" autoComplete="off" spellCheck={false} placeholder="https://" {...register('salesContactUrl')} />
          </Field>
          <Field htmlFor="bs-fee" label={t('withdrawalCommissionPct')} help={t('withdrawalCommissionHelp')} error={msg(errors.withdrawalCommissionPct?.message)}>
            <Input id="bs-fee" type="number" inputMode="numeric" min={0} max={50} step={1} {...register('withdrawalCommissionPct')} />
          </Field>
          <Field htmlFor="bs-min" label={t('withdrawalMinUsd')} help={t('withdrawalMinHelp')} error={msg(errors.withdrawalMinUsd?.message)}>
            <Input id="bs-min" inputMode="decimal" autoComplete="off" {...register('withdrawalMinUsd')} />
          </Field>
          <Field htmlFor="bs-contact" label={t('contactEmail')} help={t('contactEmailHelp')} error={msg(errors.contactEmail?.message)}>
            <Input id="bs-contact" type="email" autoComplete="off" spellCheck={false} {...register('contactEmail')} />
          </Field>
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
