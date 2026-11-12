'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useRef, useState, type FormEvent } from 'react';
import * as z from 'zod/mini';
import { Alert, Badge, Button, Card, Checkbox, Field, Input, KeyValue, Select, useToast, Widget } from '@/components/ui';
import { LinkedAccounts } from '@/components/auth/linked-accounts';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { PatchUser, RoleView, UserWithRoles } from '@/lib/api/types';
import { LOCALE_NAMES, SUPPORTED_LOCALES, isLocale } from '@/lib/i18n/locale';
import { isValidZone } from '@/lib/i18n/timezone';
import { USER_STATUS_TONE } from '../user-status';
import { SuspendUserDialog } from './suspend-user-dialog';

const schema = z.object({
  displayName: z.string().check(z.trim(), z.minLength(2, 'required'), z.maxLength(200)),
  locale: z.enum(['es', 'en']),
  // Vacío se admite (el backend deja la zona por defecto); si hay valor, Intl debe entenderlo.
  timezone: z.string().check(z.trim(), z.refine((v) => !v || isValidZone(v), 'timezoneInvalid')),
  status: z.enum(['PENDING', 'ACTIVE', 'SUSPENDED']),
  // Cédula o documento: vacío la borra; el servidor admite hasta 30 caracteres tras recortar.
  nationalId: z.string().check(z.trim(), z.maxLength(30, 'nationalIdTooLong')),
});

export interface UserDetailProps { initial: UserWithRoles; roles: RoleView[]; canManage: boolean; canManageRoles: boolean; canManageMembership: boolean }

export function UserDetail({ initial, roles, canManage, canManageRoles, canManageMembership }: UserDetailProps) {
  const t = useTranslations('admin.users');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const ta = useTranslations('auth');
  const tp = useTranslations('profile');
  const { toast } = useToast();
  const router = useRouter();
  const { user } = initial;

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: { displayName: user.displayName, locale: isLocale(user.locale) ? user.locale : 'es', timezone: user.timezone ?? '', status: user.status, nationalId: user.nationalId ?? '' },
    mutate: async (v) => {
      // `PENDING` no se puede fijar desde aquí: solo se envía `status` si la cuenta ya está activa o suspendida.
      const body: PatchUser = { displayName: v.displayName, locale: v.locale, timezone: v.timezone };
      if (user.status !== 'PENDING') body.status = v.status;
      // Solo viaja si cambió: reenviar la misma cédula no aporta nada.
      if (v.nationalId !== (user.nationalId ?? '')) body.nationalId = v.nationalId;
      try {
        await api.patch(`tenant/users/${encodeURIComponent(user.id)}`, body);
      } catch (e) {
        if (isApiError(e) && e.code === 'CONFLICT') throw new ApiError(e.status, e.code, t('statusConflict'));
        throw e;
      }
    },
    onSuccess: () => { saved.current = true; toast({ title: t('saved'), tone: 'success' }); router.refresh(); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const msg = (m?: string) => (m === 'required' ? ta('fieldRequired') : m === 'timezoneInvalid' ? tp('timezoneInvalid') : m === 'nationalIdTooLong' ? t('nationalIdTooLong') : m);

  // Suspender a quien hoy está activo pasa por una confirmación: suspenderlo cancela el cobro de su membresía.
  const [suspending, setSuspending] = useState(false);
  // Se valida el formulario ANTES de abrir el diálogo: nada irreversible (baja, reembolso) puede ocurrir con datos que luego no se guardarían.
  const submit = (e: FormEvent<HTMLFormElement>) => {
    if (user.status === 'ACTIVE' && watch('status') === 'SUSPENDED') { e.preventDefault(); void form.trigger().then((valid) => { if (valid) setSuspending(true); }); } else void onSubmit(e);
  };
  const saved = useRef(false);
  const suspend = async () => { saved.current = false; await onSubmit(); return saved.current; };

  const [selected, setSelected] = useState<string[]>(initial.roles);
  const [savedRoles, setSavedRoles] = useState<string[]>(initial.roles);
  const [rolesPending, setRolesPending] = useState(false);
  const [rolesError, setRolesError] = useState<string | null>(null);
  const rolesDirty = selected.length !== savedRoles.length || selected.some((c) => !savedRoles.includes(c));
  const toggleRole = (code: string, on: boolean) => setSelected((s) => (on ? [...s, code] : s.filter((c) => c !== code)));
  const saveRoles = async () => {
    setRolesError(null); setRolesPending(true);
    try {
      await api.put(`tenant/users/${encodeURIComponent(user.id)}/roles`, { roles: selected });
      setSavedRoles(selected);
      toast({ title: t('rolesSaved'), tone: 'success' });
      router.refresh();
    } catch (e) {
      setRolesError(isApiError(e) && e.code === 'CONFLICT' ? t('lastAdmin') : isApiError(e) && e.message ? e.message : te('generic'));
    } finally { setRolesPending(false); }
  };

  const statusOptions = (['ACTIVE', 'SUSPENDED'] as const).map((s) => ({ value: s, label: t(`status${s}`) }));
  const catalog = new Map(roles.map((r) => [r.code, r]));

  return (
    <div className="flex flex-col gap-7">
      <Card>
        <KeyValue columns={2} items={[
          { label: t('username'), value: <span className="font-mono">{user.username}</span> },
          { label: t('email'), value: user.email },
          { label: t('authMethod'), value: user.authMethod },
          { label: t('status'), value: <div className="flex flex-wrap items-center gap-3"><Badge tone={USER_STATUS_TONE[user.status] ?? 'neutral'} dot>{t(`status${user.status}`)}</Badge>{user.locked ? <Badge tone="danger">{t('locked')}</Badge> : null}</div> },
        ]} />
      </Card>

      {canManage ? (
        <Widget title={t('profile')}>
          <form onSubmit={submit} noValidate className="grid max-w-xl gap-7">
            {formError ? <Alert tone="danger">{formError}</Alert> : null}
            <Field htmlFor="displayName" label={t('displayName')} error={msg(errors.displayName?.message)} required requiredLabel={tc('required')}>
              <Input id="displayName" autoComplete="off" {...register('displayName')} />
            </Field>
            <Field htmlFor="locale" label={t('locale')} error={msg(errors.locale?.message)}>
              <Select id="locale" value={watch('locale')} onValueChange={(v) => setValue('locale', v === 'en' ? 'en' : 'es', { shouldDirty: true })}
                options={SUPPORTED_LOCALES.map((l) => ({ value: l, label: LOCALE_NAMES[l] }))} />
            </Field>
            <Field htmlFor="timezone" label={t('timezone')} help={tp('timezoneHelp')} error={msg(errors.timezone?.message)}>
              <Input id="timezone" autoComplete="off" {...register('timezone')} />
            </Field>
            <Field htmlFor="nationalId" label={t('nationalId')} error={msg(errors.nationalId?.message)}>
              <Input id="nationalId" autoComplete="off" {...register('nationalId')} />
            </Field>
            {user.status === 'PENDING' ? (
              <Alert tone="info">{t('pendingNote')}</Alert>
            ) : (
              <Field htmlFor="status" label={t('status')} error={msg(errors.status?.message)}>
                <Select id="status" value={watch('status')} onValueChange={(v) => setValue('status', v === 'SUSPENDED' ? 'SUSPENDED' : 'ACTIVE', { shouldDirty: true })} options={statusOptions} />
              </Field>
            )}
            <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
          </form>
        </Widget>
      ) : null}
      {canManage ? <SuspendUserDialog open={suspending} onOpenChange={setSuspending} userId={user.id} name={user.displayName} canManageMembership={canManageMembership} onSuspend={suspend} /> : null}

      {canManage ? <LinkedAccounts userId={user.id} /> : null}

      <Widget title={t('roles')}>
        {canManageRoles ? (
          <div className="grid max-w-xl gap-7">
            {rolesError ? <Alert tone="danger">{rolesError}</Alert> : null}
            <p className="text-sm text-fg-muted">{t('rolesHelp')}</p>
            <fieldset className="grid gap-5">
              <legend className="sr-only">{t('roles')}</legend>
              {roles.map((r) => <Checkbox key={r.id} id={`role-${r.code}`} label={r.name} description={r.code} checked={selected.includes(r.code)} onCheckedChange={(on) => toggleRole(r.code, on)} />)}
            </fieldset>
            <div><Button onClick={saveRoles} loading={rolesPending} disabled={!rolesDirty}>{t('saveRoles')}</Button></div>
          </div>
        ) : initial.roles.length === 0 ? (
          <p className="text-sm text-fg-muted">{t('noRoles')}</p>
        ) : (
          <div className="flex flex-wrap gap-4">{initial.roles.map((c) => <Badge key={c} tone="accent">{catalog.get(c)?.name ?? c}</Badge>)}</div>
        )}
      </Widget>
    </div>
  );
}
