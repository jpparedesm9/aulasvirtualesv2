'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useNavigate } from '@/lib/nav/use-navigate';
import * as z from 'zod/mini';
import { Alert, Button, Field, Input, PasswordInput } from '@/components/ui';
import { required } from '@/components/forms/schemas';
import { useApiForm } from '@/components/forms/use-api-form';
import { apiFetch } from '@/lib/api/client';
import { safeNext } from '@/lib/auth/safe-next';

const schema = z.object({ login: required(), password: required() });

/** Formulario de acceso compartido por tenant y plataforma (el BFF decide el kind por host). */
export function LoginForm({ next }: { next: string }) {
  const t = useTranslations('auth');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const router = useRouter();
  const navigate = useNavigate();
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { login: '', password: '' }, fallbackError: te('network'),
    mutate: (v) => apiFetch('auth/login', { method: 'POST', body: v, retry: false }),
    onSuccess: () => { navigate.replace(safeNext(next)); router.refresh(); },
  });
  const { register, formState: { errors } } = form;
  const msg = (m?: string) => (m === 'required' ? t('fieldRequired') : m);
  return (
    <form onSubmit={onSubmit} noValidate className="grid gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="login" label={t('login')} error={msg(errors.login?.message)} required requiredLabel={tc('required')}>
        <Input id="login" autoComplete="username" autoFocus {...register('login')} />
      </Field>
      <Field htmlFor="password" label={t('password')} error={msg(errors.password?.message)} required requiredLabel={tc('required')}>
        <PasswordInput id="password" showLabel={tc('showPassword')} hideLabel={tc('hidePassword')} {...register('password')} />
      </Field>
      <Button type="submit" size="lg" loading={pending} className="w-full">{t('signIn')}</Button>
    </form>
  );
}
