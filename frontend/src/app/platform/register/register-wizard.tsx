'use client';
import { zodResolver } from '@hookform/resolvers/zod';
import { useLocale, useTranslations } from 'next-intl';
import { useNavigate } from '@/lib/nav/use-navigate';
import { forwardRef, useEffect, useState, type FormEvent } from 'react';
import { useForm, useWatch, type FieldPath, type Resolver } from 'react-hook-form';
import * as z from 'zod/mini';
import { Alert, Button, Field, FormMessage, Input, PasswordInput, ProgressBar, Select, Switch, type InputProps } from '@/components/ui';
import { newPassword } from '@/components/forms/schemas';
import { apiFetch } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { TenantRegistrationResult } from '@/lib/api/types';
import { LOCALE_NAMES, SUPPORTED_LOCALES } from '@/lib/i18n/locale';
import { HOSTNAME_RE } from '@/lib/utils/hostname';

const SLUG_RE = /^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])?$/;
// Mensajes = claves de i18n que `msg` traduce al pintar.
const schema = z.object({
  institutionName: z.string().check(z.minLength(2, 'required'), z.maxLength(200, 'required')),
  slug: z.string().check(z.regex(SLUG_RE, 'slugInvalid')),
  useCustomDomain: z.boolean(),
  customDomain: z.string().check(z.maxLength(253, 'domainInvalid')),
  adminDisplayName: z.string().check(z.minLength(2, 'required'), z.maxLength(200, 'required')),
  adminEmail: z.email('emailInvalid'),
  adminPassword: newPassword(),
  locale: z.enum(['es', 'en']),
  couponCode: z.string().check(z.trim(), z.maxLength(64, 'couponInvalid')),
}).check(z.refine((v) => !v.useCustomDomain || HOSTNAME_RE.test(v.customDomain.trim()), { path: ['customDomain'], error: 'domainInvalid' }));
type Values = z.input<typeof schema>;
type Step = 1 | 2 | 3;

const STEP_FIELDS: Record<Step, FieldPath<Values>[]> = {
  1: ['institutionName'],
  2: ['slug', 'useCustomDomain', 'customDomain'],
  3: ['adminDisplayName', 'adminEmail', 'adminPassword', 'locale', 'couponCode'],
};
const stepOf = (field: string): Step | null => ([1, 2, 3] as const).find((s) => (STEP_FIELDS[s] as string[]).includes(field.split('.')[0]!)) ?? null;

type Check = { slug: string; state: 'available' | 'taken' | 'unknown'; hostname?: string };

/** Entrada con sufijo en línea (`.{baseDomain}`). Reenvía todo al `Input`, de modo que `Field` cablea los `aria-*` sobre el control real. */
const SuffixInput = forwardRef<HTMLInputElement, InputProps & { suffix: string }>(function SuffixInput({ suffix, ...props }, ref) {
  return (
    <div className="flex items-center gap-4">
      <Input ref={ref} className="min-w-0 flex-1" {...props} />
      <span className="shrink-0 text-sm text-fg-muted">{suffix}</span>
    </div>
  );
});

function passwordScore(p: string): number {
  return [p.length >= 10, /[A-Z]/.test(p), /\d/.test(p), /[^A-Za-z0-9]/.test(p)].filter(Boolean).length;
}
const METER_TONE = ['coral', 'coral', 'xp', 'accent', 'success'] as const;

/** Valores iniciales (los precarga la landing). `listed` pide aparecer en el directorio público. */
export interface RegisterInitial { institutionName?: string; slug?: string; listed?: boolean; couponCode?: string }

export function RegisterWizard({ baseDomain, initial }: { baseDomain: string; initial?: RegisterInitial }) {
  const t = useTranslations('register');
  const ta = useTranslations('auth');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const locale = useLocale();
  const navigate = useNavigate();
  // Con nombre y subdominio válidos precargados (desde la landing) se empieza en «Acceso», donde se ve la disponibilidad.
  const prefilled = (initial?.institutionName ?? '').trim().length >= 2 && SLUG_RE.test(initial?.slug ?? '');
  const [step, setStep] = useState<Step>(prefilled ? 2 : 1);
  const [check, setCheck] = useState<Check | null>(null);
  const [pending, setPending] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);

  const form = useForm<Values, unknown, z.output<typeof schema>>({
    resolver: zodResolver(schema) as unknown as Resolver<Values, unknown, z.output<typeof schema>>,
    mode: 'onBlur',
    defaultValues: { institutionName: initial?.institutionName ?? '', slug: initial?.slug ?? '', useCustomDomain: false, customDomain: '', adminDisplayName: '', adminEmail: '', adminPassword: '', locale: locale === 'en' ? 'en' : 'es', couponCode: initial?.couponCode ?? '' },
  });
  const { register, control, setValue, setError, trigger, formState: { errors } } = form;
  const [slug, useCustomDomain, password, localeValue] = useWatch({ control, name: ['slug', 'useCustomDomain', 'adminPassword', 'locale'] });

  // Disponibilidad del subdominio con debounce de 400 ms. El estado mostrado se deriva: un resultado solo vale para el `slug` que lo originó.
  const slugValid = SLUG_RE.test(slug);
  useEffect(() => {
    if (!slugValid) return;
    const ctl = new AbortController();
    const timer = setTimeout(() => {
      apiFetch<{ available: boolean; hostname: string }>(`public/slugs/${encodeURIComponent(slug)}/availability`, { retry: false, signal: ctl.signal })
        .then((r) => setCheck({ slug, state: r.available ? 'available' : 'taken', hostname: r.hostname }))
        .catch(() => { if (!ctl.signal.aborted) setCheck({ slug, state: 'unknown' }); });
    }, 400);
    return () => { clearTimeout(timer); ctl.abort(); };
  }, [slug, slugValid]);
  const current = check?.slug === slug ? check : null;
  const slugStatus = !slugValid ? null : !current ? 'checking' : current.state;

  const msg = (m?: string) => {
    if (!m) return undefined;
    if (m === 'required') return ta('fieldRequired');
    if (m === 'emailInvalid') return ta('emailInvalid');
    if (m === 'passwordHint') return ta('passwordHint');
    if (m === 'slugInvalid' || m === 'domainInvalid') return t(m);
    if (m === 'couponInvalid') return ta('fieldRequired');
    return m; // texto del backend
  };

  const goNext = async () => {
    if (!(await trigger(STEP_FIELDS[step]))) return;
    if (step === 2 && slugStatus === 'taken') return;
    setStep((step + 1) as Step);
  };

  const failAt = (target: Step | null) => { if (target) setStep(target); };

  const submit = form.handleSubmit(async (v) => {
    setFormError(null); setPending(true);
    const couponCode = v.couponCode.trim().toUpperCase();
    try {
      const result = await apiFetch<TenantRegistrationResult>('public/registrations', {
        method: 'POST', retry: false,
        body: { institutionName: v.institutionName.trim(), slug: v.slug, customDomain: v.useCustomDomain ? v.customDomain.trim() : null, adminEmail: v.adminEmail, adminPassword: v.adminPassword, adminDisplayName: v.adminDisplayName.trim(), locale: v.locale, ...(initial?.listed ? { listed: true } : {}), ...(couponCode ? { couponCode } : {}) },
      });
      // `couponTried` permite a la página final avisar si el código no se pudo aplicar (el backend nunca rechaza el registro por el cupón).
      try { sessionStorage.setItem('av_registration', JSON.stringify(couponCode ? { ...result, couponTried: true } : result)); } catch { /* sin storage la página final no tiene datos: el usuario vuelve a /register */ }
      navigate.push('/register/done');
    } catch (e) {
      if (!isApiError(e)) { setFormError(te('network')); return; }
      const fields = Object.entries(e.fieldErrors);
      if (e.code === 'SLUG_TAKEN') { setCheck({ slug: v.slug, state: 'taken' }); setStep(2); return; }
      if (e.code === 'SLUG_INVALID') { setError('slug', { message: e.message || t('slugInvalid') }); setStep(2); return; }
      if (e.code === 'DOMAIN_TAKEN' || e.code === 'DOMAIN_INVALID') { setError('customDomain', { message: e.message || t('domainInvalid') }); setStep(2); return; }
      if (e.code === 'RATE_LIMITED') { setFormError(ta('rateLimited')); return; }
      if (e.code === 'PASSWORD_POLICY' || e.code === 'VALIDATION') {
        const mapped = fields.filter(([f]) => stepOf(f));
        for (const [f, m] of mapped) setError(f as FieldPath<Values>, { message: m });
        if (mapped.length) { failAt(Math.min(...mapped.map(([f]) => stepOf(f)!)) as Step); return; }
        if (e.code === 'PASSWORD_POLICY') { setError('adminPassword', { message: e.message || ta('passwordHint') }); return; }
      }
      setFormError(e.message || te('generic'));
    } finally { setPending(false); }
  }, () => {
    // Fallo de validación en el cliente (no debería ocurrir tras validar cada paso): se vuelve al primer paso con error.
    const first = Object.keys(form.formState.errors).map(stepOf).filter((s): s is Step => s !== null).sort()[0];
    failAt(first ?? null);
  });

  const onFormSubmit = (e: FormEvent<HTMLFormElement>) => {
    // Con un único campo en pantalla, Enter envía el formulario aunque no haya botón de envío: en los pasos 1–2 avanza.
    if (step < 3) { e.preventDefault(); void goNext(); return; }
    void submit(e);
  };

  const slugReg = register('slug');
  const domainReg = register('customDomain');
  const score = passwordScore(password);
  const steps = [t('stepInstitution'), t('stepAccess'), t('stepAdmin')];
  const showTaken = slugStatus === 'taken';

  return (
    <form onSubmit={onFormSubmit} noValidate className="grid gap-8">
      <ol aria-label={t('steps')} className="flex items-center gap-6 text-sm">
        {steps.map((label, i) => {
          const n = i + 1;
          return (
            <li key={label} aria-current={n === step ? 'step' : undefined} className={n === step ? 'flex items-center gap-4 font-semibold text-fg-primary' : 'flex items-center gap-4 text-fg-muted'}>
              <span aria-hidden className={n <= step ? 'grid size-avatar-sm place-items-center rounded-full bg-accent text-xs text-fg-on-brand' : 'grid size-avatar-sm place-items-center rounded-full bg-fill-subtle text-xs'}>{n}</span>
              {label}
            </li>
          );
        })}
      </ol>
      {formError ? <Alert tone="danger">{formError}</Alert> : null}

      {step === 1 ? (
        <Field htmlFor="institutionName" label={t('institutionName')} error={msg(errors.institutionName?.message)} required requiredLabel={tc('required')}>
          <Input id="institutionName" autoComplete="organization" autoFocus {...register('institutionName')} />
        </Field>
      ) : null}

      {step === 2 ? (
        <div className="grid gap-7">
          <Field htmlFor="slug" label={t('slug')} help={t('slugHelp')} error={msg(errors.slug?.message)} required requiredLabel={tc('required')}>
            <SuffixInput id="slug" suffix={`.${baseDomain}`} autoComplete="off" autoCapitalize="none" spellCheck={false} autoFocus aria-describedby="slug-status" invalid={showTaken || undefined}
              {...slugReg} onChange={(e) => { e.target.value = e.target.value.toLowerCase(); void slugReg.onChange(e); }} />
            <div id="slug-status" aria-live="polite" className="min-h-4">
              {slugStatus === 'checking' ? <FormMessage>{t('slugChecking')}</FormMessage> : null}
              {slugStatus === 'available' ? <FormMessage tone="success">{t('slugAvailable', { hostname: current?.hostname ?? `${slug}.${baseDomain}` })}</FormMessage> : null}
              {showTaken ? <FormMessage tone="error">{t('slugTaken')}</FormMessage> : null}
            </div>
          </Field>
          <Switch id="useCustomDomain" label={t('useOwnDomain')} checked={useCustomDomain} onCheckedChange={(v) => setValue('useCustomDomain', v, { shouldDirty: true })} />
          {useCustomDomain ? (
            <Field htmlFor="customDomain" label={t('customDomain')} help={t('customDomainHelp')} error={msg(errors.customDomain?.message)} required requiredLabel={tc('required')}>
              <Input id="customDomain" autoComplete="off" autoCapitalize="none" spellCheck={false} autoFocus {...domainReg} onChange={(e) => { e.target.value = e.target.value.toLowerCase(); void domainReg.onChange(e); }} />
            </Field>
          ) : null}
        </div>
      ) : null}

      {step === 3 ? (
        <div className="grid gap-7">
          <Field htmlFor="adminDisplayName" label={t('adminName')} error={msg(errors.adminDisplayName?.message)} required requiredLabel={tc('required')}>
            <Input id="adminDisplayName" autoComplete="name" autoFocus {...register('adminDisplayName')} />
          </Field>
          <Field htmlFor="adminEmail" label={t('adminEmail')} error={msg(errors.adminEmail?.message)} required requiredLabel={tc('required')}>
            <Input id="adminEmail" type="email" autoComplete="email" {...register('adminEmail')} />
          </Field>
          <Field htmlFor="adminPassword" label={t('adminPassword')} help={ta('passwordHint')} error={msg(errors.adminPassword?.message)} required requiredLabel={tc('required')}>
            <PasswordInput id="adminPassword" autoComplete="new-password" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('adminPassword')} />
            <ProgressBar value={score * 25} tone={METER_TONE[score]} label={`${t('passwordStrength')}: ${t('passwordRules', { met: score })}`} />
          </Field>
          <Field htmlFor="locale" label={t('locale')}>
            <Select id="locale" value={localeValue} onValueChange={(v) => setValue('locale', v as 'es' | 'en', { shouldDirty: true })} options={SUPPORTED_LOCALES.map((l) => ({ value: l, label: LOCALE_NAMES[l] }))} />
          </Field>
          <Field htmlFor="couponCode" label={t('couponCode')} help={t('couponCodeHelp')} error={msg(errors.couponCode?.message)}>
            <Input id="couponCode" autoComplete="off" autoCapitalize="characters" spellCheck={false} className="font-mono" {...register('couponCode')} />
          </Field>
        </div>
      ) : null}

      <div className="flex items-center justify-between gap-6">
        {step > 1 ? <Button type="button" variant="secondary" disabled={pending} onClick={() => setStep((step - 1) as Step)}>{tc('back')}</Button> : <span />}
        {step < 3
          // `key` distinto: si React reutilizase el nodo, el clic que avanza al paso 3 acabaría convirtiéndose en un envío (type button → submit en pleno clic).
          ? <Button key="next" type="button" onClick={() => void goNext()}>{tc('continue')}</Button>
          : <Button key="submit" type="submit" loading={pending}>{pending ? t('creating') : t('submit')}</Button>}
      </div>
    </form>
  );
}
