'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Field, Input, PasswordInput } from '@/components/ui';
import { Link } from '@/components/ui/link';
import { useApiForm } from '@/components/forms/use-api-form';
import { ApiError, isApiError } from '@/lib/api/problem';
import { membershipApi } from '@/lib/membership/api';
import { goToPayPal } from '@/lib/membership/approval';

const schema = z.object({
  displayName: z.string().check(z.trim(), z.minLength(1, 'required'), z.maxLength(120, 'tooLong')),
  email: z.email('emailInvalid'),
  password: z.string().check(z.minLength(8, 'passwordShort'), z.maxLength(128, 'tooLong')),
});
const LOCAL_ERRORS = new Set(['required', 'tooLong', 'emailInvalid', 'passwordShort']);

/** Alta pública: crea la cuenta (PENDING) y lleva a PayPal, o pide confirmar el correo si la membresía es gratuita. */
export function JoinForm({ free, navigate = goToPayPal }: { free: boolean; navigate?: (url: string) => void }) {
  const t = useTranslations('membership.join');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const locale = useLocale();
  const [sent, setSent] = useState(false);
  const [exists, setExists] = useState(false);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { displayName: '', email: '', password: '' }, fallbackError: te('network'),
    mutate: async (v) => {
      setExists(false);
      try {
        const r = await membershipApi.join({ ...v, locale: locale === 'en' ? 'en' : 'es' });
        if (r.confirmationSent) setSent(true);
        else if (r.approvalUrl) navigate(r.approvalUrl);
        else throw new Error('approvalUrl');
      } catch (e) {
        if (isApiError(e)) {
          if (e.code === 'MEMBERSHIP_EXISTS') { setExists(true); throw new ApiError(e.status, e.code, t('exists')); }
          if (e.code === 'MEMBERSHIP_CLOSED') throw new ApiError(e.status, e.code, t('closed'));
          if (e.code === 'RATE_LIMITED') throw new ApiError(e.status, e.code, t('tooMany'));
          if (e.code === 'PAYPAL_ERROR' || e.code === 'PAYPAL_NOT_CONFIGURED') throw new ApiError(e.status, e.code, t('paypalError'));
        }
        throw e;
      }
    },
  });
  if (sent) return <Alert tone="success" title={t('checkEmailTitle')}>{t('checkEmail')}</Alert>;
  const { register, formState: { errors } } = form;
  const msg = (m?: string) => (m && LOCAL_ERRORS.has(m) ? t(`errors.${m}` as 'errors.required') : m);
  return (
    <form onSubmit={onSubmit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger" action={exists ? <Link href="/login">{t('signIn')}</Link> : undefined}>{formError}</Alert> : null}
      <Field htmlFor="join-name" label={t('name')} error={msg(errors.displayName?.message)} required requiredLabel={tc('required')}>
        <Input id="join-name" autoComplete="name" {...register('displayName')} />
      </Field>
      <Field htmlFor="join-email" label={t('email')} error={msg(errors.email?.message)} required requiredLabel={tc('required')}>
        <Input id="join-email" type="email" autoComplete="email" {...register('email')} />
      </Field>
      <Field htmlFor="join-password" label={t('password')} help={t('passwordHelp')} error={msg(errors.password?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="join-password" autoComplete="new-password" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('password')} />
      </Field>
      <Button type="submit" size="lg" loading={pending} className="w-full">{free ? t('submitFree') : t('submitPaid')}</Button>
      {free ? null : <p className="text-xs text-fg-muted">{t('paypalNote')}</p>}
    </form>
  );
}
