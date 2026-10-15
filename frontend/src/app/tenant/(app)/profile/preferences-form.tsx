'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import * as z from 'zod/mini';
import { Alert, Button, Field, Select, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { isValidZone } from '@/lib/i18n/timezone';
import { TimezoneField } from './timezone-field';

const schema = z.object({
  locale: z.enum(['es', 'en']),
  // Vacío se admite (el backend lo guarda como UTC); si hay valor, Intl debe entenderlo (el backend exige además que sea IANA).
  timezone: z.string().check(z.trim(), z.refine((v) => !v || isValidZone(v), 'timezoneInvalid')),
});

export interface PreferencesFormProps { locale: 'es' | 'en'; timezone: string; locales: { value: string; label: string }[] }

/**
 * Idioma y zona horaria del propio usuario (`PATCH /api/tenant/me/preferences`), para quien no tiene `users:manage`: el nombre y el
 * estado los sigue cambiando un administrador. «Usar la de este dispositivo» rellena la zona del navegador.
 */
export function PreferencesForm({ locale, timezone, locales }: PreferencesFormProps) {
  const t = useTranslations('profile');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { locale, timezone }, fallbackError: te('network'),
    mutate: async (v) => {
      await api.patch('tenant/me/preferences', { locale: v.locale, timezone: v.timezone });
      // Solo si se cambió el idioma del perfil se aplica también a la interfaz (cookie): comparar con el de la interfaz devolvería al del
      // perfil a quien solo cambió la zona tras pasar la interfaz a otro idioma. Si la cookie falla no se reporta.
      if (v.locale !== locale) await api.post('locale', { locale: v.locale }).catch(() => undefined);
    },
    onSuccess: () => { toast({ title: t('preferencesSaved'), tone: 'success' }); router.refresh(); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const msg = (m?: string) => (m === 'timezoneInvalid' ? t('timezoneInvalid') : m);
  return (
    <form onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="locale" label={t('locale')} error={msg(errors.locale?.message)}>
        <Select id="locale" value={watch('locale')} onValueChange={(v) => setValue('locale', v as 'es' | 'en', { shouldDirty: true })} options={locales} />
      </Field>
      <TimezoneField error={msg(errors.timezone?.message)} input={register('timezone')}
        onUseDevice={(zone) => setValue('timezone', zone, { shouldDirty: true, shouldValidate: true })} />
      <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
    </form>
  );
}
