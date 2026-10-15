'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import * as z from 'zod/mini';
import { Alert, Button, Field, Input, Select, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { isValidZone } from '@/lib/i18n/timezone';
import { TimezoneField } from './timezone-field';

const schema = z.object({
  displayName: z.string().check(z.trim(), z.minLength(1, 'required'), z.maxLength(120)),
  locale: z.enum(['es', 'en']),
  // Vacío se admite (el backend deja la zona por defecto); si hay valor, Intl debe entenderlo.
  timezone: z.string().check(z.trim(), z.refine((v) => !v || isValidZone(v), 'timezoneInvalid')),
});

export interface ProfileFormProps { userId: string; displayName: string; locale: 'es' | 'en'; timezone: string; locales: { value: string; label: string }[] }

export function ProfileForm({ userId, displayName, locale, timezone, locales }: ProfileFormProps) {
  const t = useTranslations('profile');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const ta = useTranslations('auth');
  const { toast } = useToast();
  const router = useRouter();
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { displayName, locale, timezone }, fallbackError: te('network'),
    mutate: async (v) => {
      // `timezone: ''` (campo vacío) también se envía: es la forma de borrar la zona horaria guardada.
      await api.patch(`tenant/users/${userId}`, { displayName: v.displayName, locale: v.locale, timezone: v.timezone });
      // Si se cambió el idioma del perfil, se aplica también a la interfaz de inmediato (cookie); con el de la interfaz como referencia,
      // cambiar solo la zona devolvería la interfaz al idioma del perfil. El perfil ya está guardado: si esto falla no se reporta error
      // (la cookie se vuelve a sembrar con el idioma del usuario en la próxima sesión).
      if (v.locale !== locale) await api.post('locale', { locale: v.locale }).catch(() => undefined);
    },
    onSuccess: () => { toast({ title: t('saved'), tone: 'success' }); router.refresh(); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const msg = (m?: string) => (m === 'required' ? ta('fieldRequired') : m === 'timezoneInvalid' ? t('timezoneInvalid') : m);
  return (
    <form onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="displayName" label={t('displayName')} error={msg(errors.displayName?.message)} required requiredLabel={tc('required')}>
        <Input id="displayName" autoComplete="name" {...register('displayName')} />
      </Field>
      <Field htmlFor="locale" label={t('locale')} error={msg(errors.locale?.message)}>
        <Select id="locale" value={watch('locale')} onValueChange={(v) => setValue('locale', v as 'es' | 'en', { shouldDirty: true })} options={locales} />
      </Field>
      <TimezoneField error={msg(errors.timezone?.message)} input={register('timezone')}
        onUseDevice={(zone) => setValue('timezone', zone, { shouldDirty: true, shouldValidate: true })} />
      <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
    </form>
  );
}
