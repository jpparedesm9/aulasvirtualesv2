'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useLocale, useTranslations } from 'next-intl';
import { useRef, useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, Link, PasswordInput, Select, useToast } from '@/components/ui';
import { newPassword } from '@/components/forms/schemas';
import { useApiForm } from '@/components/forms/use-api-form';
import { api, useApiQuery } from '@/lib/api/hooks';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { RoleView, UserWithRoles } from '@/lib/api/types';
import { LOCALE_NAMES, SUPPORTED_LOCALES, isLocale } from '@/lib/i18n/locale';

const schema = z.object({
  username: z.string().check(z.regex(/^[a-z0-9._-]{3,64}$/, 'usernameInvalid')),
  email: z.email('emailInvalid'),
  displayName: z.string().check(z.trim(), z.minLength(2, 'required'), z.maxLength(200)),
  password: newPassword(),
  locale: z.enum(['es', 'en']),
  roles: z.array(z.string()),
  sendWelcome: z.boolean(),
});

export interface CreateUserDialogProps { open: boolean; onOpenChange: (open: boolean) => void; canManageRoles: boolean; canManageBilling?: boolean }

export function CreateUserDialog({ open, onOpenChange, canManageRoles, canManageBilling = false }: CreateUserDialogProps) {
  const t = useTranslations('admin.users');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const ta = useTranslations('auth');
  const current = useLocale();
  const { toast } = useToast();
  const qc = useQueryClient();
  const rolesFailed = useRef(false);
  // `useApiForm` solo expone el texto del error: el código se guarda aparte para ofrecer «Ver planes» junto al aviso de tope.
  const [planLimit, setPlanLimit] = useState(false);
  const { data: roles = [] } = useApiQuery<RoleView[]>(['roles'], 'tenant/roles', { enabled: canManageRoles });

  const { form, onSubmit, formError, pending, clearFormError } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: { username: '', email: '', displayName: '', password: '', locale: isLocale(current) ? current : 'es', roles: [], sendWelcome: true },
    mutate: async (v) => {
      rolesFailed.current = false;
      setPlanLimit(false);
      let created: UserWithRoles;
      try {
        created = await api.post<UserWithRoles>('tenant/users', { username: v.username, email: v.email, displayName: v.displayName, password: v.password, locale: v.locale, sendWelcome: v.sendWelcome });
      } catch (e) {
        // El backend no distingue qué campo está repetido (CONFLICT genérico): mensaje de formulario.
        if (isApiError(e) && e.code === 'CONFLICT') throw new ApiError(e.status, e.code, t('duplicate'));
        if (isApiError(e) && e.code === 'PLAN_LIMIT_REACHED') {
          // El tope lo decide el servidor: el uso mostrado en la página puede ir atrasado, así que se vuelve a leer.
          setPlanLimit(true);
          void qc.invalidateQueries({ queryKey: ['me'] });
          const { maxUsers, used } = e.problem ?? {};
          throw new ApiError(e.status, e.code, maxUsers !== undefined && used !== undefined ? t('planLimit', { max: maxUsers, used }) : t('planLimitGeneric'));
        }
        if (isApiError(e) && e.code === 'PASSWORD_POLICY') throw new ApiError(e.status, e.code, e.message, { password: e.message || ta('passwordHint') });
        throw e;
      }
      // El backend ignora `roles` al crear: se asignan después. Si falla, el usuario ya existe (no se reintenta la creación).
      if (v.roles.length > 0) {
        try { await api.put(`tenant/users/${encodeURIComponent(created.user.id)}/roles`, { roles: v.roles }); } catch { rolesFailed.current = true; }
      }
    },
    onSuccess: async () => {
      await Promise.all([qc.invalidateQueries({ queryKey: ['users'] }), qc.invalidateQueries({ queryKey: ['me'] })]); // `me` trae el uso del plan
      toast(rolesFailed.current ? { title: t('rolesFailed'), tone: 'danger' } : { title: t('created'), tone: 'success' });
      onOpenChange(false);
      form.reset();
    },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const selected = watch('roles') ?? [];
  const msg = (m?: string) => (m === 'required' ? ta('fieldRequired') : m === 'emailInvalid' ? ta('emailInvalid') : m === 'passwordHint' ? ta('passwordHint') : m === 'usernameInvalid' ? t('usernameInvalid') : m);
  const toggleRole = (code: string, on: boolean) => setValue('roles', on ? [...selected, code] : selected.filter((c) => c !== code), { shouldDirty: true });
  const pw = { showLabel: tc('showPassword'), hideLabel: tc('hidePassword') };

  return (
    <Dialog open={open} onOpenChange={(o) => { onOpenChange(o); if (!o) { form.reset(); clearFormError(); setPlanLimit(false); } }}>
      <DialogContent title={t('create')} description={t('createBody')} closeLabel={tc('close')} className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <form onSubmit={onSubmit} noValidate className="grid gap-7">
          {formError ? (
            <Alert tone="danger" action={planLimit && canManageBilling ? <Link href="/admin/billing">{t('seePlans')}</Link> : undefined}>
              <p>{formError}</p>
              {planLimit && !canManageBilling ? <p className="mt-2">{t('askAdmin')}</p> : null}
            </Alert>
          ) : null}
          <Field htmlFor="cu-displayName" label={t('displayName')} error={msg(errors.displayName?.message)} required requiredLabel={tc('required')}>
            <Input id="cu-displayName" autoComplete="off" {...register('displayName')} />
          </Field>
          <Field htmlFor="cu-username" label={t('username')} help={t('usernameHelp')} error={msg(errors.username?.message)} required requiredLabel={tc('required')}>
            <Input id="cu-username" autoComplete="off" autoCapitalize="none" spellCheck={false} {...register('username')} />
          </Field>
          <Field htmlFor="cu-email" label={t('email')} error={msg(errors.email?.message)} required requiredLabel={tc('required')}>
            <Input id="cu-email" type="email" autoComplete="off" {...register('email')} />
          </Field>
          <Field htmlFor="cu-password" label={t('tempPassword')} help={ta('passwordHint')} error={msg(errors.password?.message)} required requiredLabel={tc('required')}>
            <PasswordInput id="cu-password" autoComplete="new-password" {...pw} {...register('password')} />
          </Field>
          <Field htmlFor="cu-locale" label={t('locale')} error={msg(errors.locale?.message)}>
            <Select id="cu-locale" value={watch('locale')} onValueChange={(v) => setValue('locale', v === 'en' ? 'en' : 'es', { shouldDirty: true })}
              options={SUPPORTED_LOCALES.map((l) => ({ value: l, label: LOCALE_NAMES[l] }))} />
          </Field>
          <Checkbox id="cu-sendWelcome" label={t('sendWelcome')} description={t('sendWelcomeHelp')} checked={watch('sendWelcome')}
            onCheckedChange={(on) => setValue('sendWelcome', on, { shouldDirty: true })} />
          {canManageRoles && roles.length > 0 ? (
            <fieldset className="grid gap-5">
              <legend className="mb-4 text-sm font-medium text-fg-default">{t('roles')}</legend>
              {roles.map((r) => <Checkbox key={r.id} id={`cu-role-${r.code}`} label={r.name} description={r.code} checked={selected.includes(r.code)} onCheckedChange={(on) => toggleRole(r.code, on)} />)}
            </fieldset>
          ) : null}
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending}>{tc('create')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
