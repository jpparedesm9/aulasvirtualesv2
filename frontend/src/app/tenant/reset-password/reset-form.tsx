'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Field, Button, Link, PasswordInput } from '@/components/ui';
import { newPassword, passwordsMatch } from '@/components/forms/schemas';
import { useApiForm } from '@/components/forms/use-api-form';
import { apiFetch } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';

const schema = z.object({ newPassword: newPassword(), confirm: z.string() }).check(passwordsMatch());

export function ResetForm({ token }: { token: string }) {
  const t = useTranslations('auth');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const [done, setDone] = useState(false);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { newPassword: '', confirm: '' }, fallbackError: te('network'),
    mutate: async (v) => {
      try {
        await apiFetch('auth/password-reset/confirm', { method: 'POST', body: { token, newPassword: v.newPassword }, retry: false });
      } catch (e) {
        if (!isApiError(e)) throw e;
        if (e.code === 'TOKEN_INVALID') throw new ApiError(e.status, e.code, t('resetInvalid'));
        if (e.code === 'PASSWORD_POLICY') throw new ApiError(e.status, e.code, e.message, { newPassword: e.message || t('passwordHint') });
        if (e.code === 'RATE_LIMITED') throw new ApiError(e.status, e.code, t('rateLimited'));
        throw e;
      }
    },
    onSuccess: () => setDone(true),
  });
  const { register, formState: { errors } } = form;
  if (done) {
    return (
      <div className="grid gap-7">
        <Alert tone="success">{t('resetDone')}</Alert>
        <Link variant="button" size="lg" href="/login" className="w-full">{t('backToLogin')}</Link>
      </div>
    );
  }
  const msg = (m?: string) => (m === 'passwordsDiffer' || m === 'passwordHint' ? t(m) : m);
  return (
    <form onSubmit={onSubmit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="newPassword" label={t('newPassword')} help={t('passwordHint')} error={msg(errors.newPassword?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="newPassword" autoComplete="new-password" autoFocus showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('newPassword')} />
      </Field>
      <Field htmlFor="confirm" label={t('confirmPassword')} error={msg(errors.confirm?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="confirm" autoComplete="new-password" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('confirm')} />
      </Field>
      <Button type="submit" size="lg" loading={pending} className="w-full">{t('resetSubmit')}</Button>
    </form>
  );
}
