'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Field, Input } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { apiFetch } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';

const schema = z.object({ email: z.email('emailInvalid') });

export function ForgotForm() {
  const t = useTranslations('auth');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const [done, setDone] = useState(false);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { email: '' }, fallbackError: te('network'),
    mutate: async (v) => {
      try {
        await apiFetch('auth/password-reset/request', { method: 'POST', body: v, retry: false });
      } catch (e) {
        if (isApiError(e) && e.code === 'RATE_LIMITED') throw new ApiError(e.status, e.code, t('rateLimited'));
        throw e;
      }
    },
    // Respuesta siempre igual, exista o no el correo (no revela cuentas).
    onSuccess: () => setDone(true),
  });
  const { register, formState: { errors } } = form;
  if (done) return <Alert tone="success">{t('forgotDone')}</Alert>;
  const email = errors.email?.message;
  return (
    <form onSubmit={onSubmit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="email" label={t('email')} error={email === 'emailInvalid' ? t('emailInvalid') : email} required requiredLabel={tc('required')}>
        <Input id="email" type="email" autoComplete="email" autoFocus {...register('email')} />
      </Field>
      <Button type="submit" size="lg" loading={pending} className="w-full">{t('sendLink')}</Button>
    </form>
  );
}
