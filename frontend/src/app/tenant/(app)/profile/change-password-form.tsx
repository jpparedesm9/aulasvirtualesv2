'use client';
import { useTranslations } from 'next-intl';
import * as z from 'zod/mini';
import { Alert, Button, Field, PasswordInput, useToast } from '@/components/ui';
import { newPassword, passwordsMatch, required } from '@/components/forms/schemas';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';

const schema = z.object({ currentPassword: required(), newPassword: newPassword(), confirm: z.string() }).check(passwordsMatch());

export function ChangePasswordForm() {
  const t = useTranslations('auth');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { currentPassword: '', newPassword: '', confirm: '' }, fallbackError: te('network'),
    mutate: async (v) => {
      try {
        await api.post('auth/password/change', { currentPassword: v.currentPassword, newPassword: v.newPassword });
      } catch (e) {
        if (isApiError(e) && e.code === 'INVALID_CREDENTIALS') throw new ApiError(e.status, e.code, e.message, { currentPassword: e.message });
        if (isApiError(e) && e.code === 'PASSWORD_POLICY') throw new ApiError(e.status, e.code, e.message, { newPassword: e.message || t('passwordHint') });
        throw e;
      }
    },
    onSuccess: () => { toast({ title: t('passwordChanged'), tone: 'success' }); form.reset(); },
  });
  const { register, formState: { errors } } = form;
  const msg = (m?: string) => (m === 'required' ? t('fieldRequired') : m === 'passwordsDiffer' || m === 'passwordHint' ? t(m) : m);
  const pw = { showLabel: tc('showPassword'), hideLabel: tc('hidePassword') };
  return (
    <form onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="currentPassword" label={t('currentPassword')} error={msg(errors.currentPassword?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="currentPassword" autoComplete="current-password" {...pw} {...register('currentPassword')} />
      </Field>
      <Field htmlFor="newPassword" label={t('newPassword')} help={t('passwordHint')} error={msg(errors.newPassword?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="newPassword" autoComplete="new-password" {...pw} {...register('newPassword')} />
      </Field>
      <Field htmlFor="confirm" label={t('confirmPassword')} error={msg(errors.confirm?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="confirm" autoComplete="new-password" {...pw} {...register('confirm')} />
      </Field>
      <div><Button type="submit" loading={pending}>{t('changePassword')}</Button></div>
    </form>
  );
}
