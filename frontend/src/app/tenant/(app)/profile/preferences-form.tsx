'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useMemo } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Field, Input, Select, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { isValidZone } from '@/lib/i18n/timezone';

const schema = z.object({
  locale: z.enum(['es', 'en']),
  // Vacío se admite (el backend lo guarda como UTC); si hay valor, Intl debe entenderlo (el backend exige además que sea IANA).
  timezone: z.string().check(z.trim(), z.refine((v) => !v || isValidZone(v), 'timezoneInvalid')),
});

const ZONES_LIST_ID = 'timezone-options';

/** Zonas IANA que conoce el navegador, para sugerirlas al escribir (sin lista, el campo sigue siendo texto libre). */
function zoneOptions(): string[] {
  try { return typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : []; } catch { return []; }
}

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
  const current = useLocale();
  const zones = useMemo(() => zoneOptions(), []);
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, defaultValues: { locale, timezone }, fallbackError: te('network'),
    mutate: async (v) => {
      await api.patch('tenant/me/preferences', { locale: v.locale, timezone: v.timezone });
      // Igual que el formulario del administrador: el idioma se aplica ya a la interfaz (cookie); si esto falla no se reporta.
      if (v.locale !== current) await api.post('locale', { locale: v.locale }).catch(() => undefined);
    },
    onSuccess: () => { toast({ title: t('preferencesSaved'), tone: 'success' }); router.refresh(); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const fillDeviceZone = () => {
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
    if (zone) setValue('timezone', zone, { shouldDirty: true, shouldValidate: true });
  };
  const msg = (m?: string) => (m === 'timezoneInvalid' ? t('timezoneInvalid') : m);
  return (
    <form onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="locale" label={t('locale')} error={msg(errors.locale?.message)}>
        <Select id="locale" value={watch('locale')} onValueChange={(v) => setValue('locale', v as 'es' | 'en', { shouldDirty: true })} options={locales} />
      </Field>
      <Field htmlFor="timezone" label={t('timezone')} help={t('timezoneHelp')} error={msg(errors.timezone?.message)}>
        <Input id="timezone" autoComplete="off" list={ZONES_LIST_ID} {...register('timezone')} />
      </Field>
      <datalist id={ZONES_LIST_ID}>{zones.map((z) => <option key={z} value={z} />)}</datalist>
      <div className="flex flex-wrap items-center gap-3">
        <Button type="submit" loading={pending}>{tc('save')}</Button>
        <Button type="button" variant="ghost" onClick={fillDeviceZone}>{t('useDeviceZone')}</Button>
      </div>
    </form>
  );
}
