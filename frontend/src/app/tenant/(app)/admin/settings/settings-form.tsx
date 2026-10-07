'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import * as z from 'zod/mini';
import { Alert, Button, Checkbox, Field, FormMessage, Input, Select, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { LOCALE_NAMES, SUPPORTED_LOCALES, type Locale } from '@/lib/i18n/locale';

const schema = z.object({
  name: z.string().check(z.trim(), z.minLength(2, 'required'), z.maxLength(200)),
  defaultLocale: z.enum(['es', 'en']),
  supportedLocales: z.array(z.enum(['es', 'en'])).check(z.minLength(1, 'localesRequired')),
}).check(z.refine((v) => v.supportedLocales.includes(v.defaultLocale), { path: ['defaultLocale'], error: 'defaultNotSupported' }));

export interface SettingsFormProps {
  initial: { name: string; defaultLocale: string; supportedLocales: string[]; settings: Record<string, unknown> };
}

const asLocale = (v: string): Locale => (v === 'en' ? 'en' : 'es');

export function SettingsForm({ initial }: SettingsFormProps) {
  const t = useTranslations('admin.settings');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const ta = useTranslations('auth');
  const { toast } = useToast();
  const router = useRouter();
  const supported = SUPPORTED_LOCALES.filter((l) => initial.supportedLocales.includes(l));
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: { name: initial.name, defaultLocale: asLocale(initial.defaultLocale), supportedLocales: supported },
    // `settings` se reenvía tal cual: el backend lo reemplaza entero, así que enviar `{}` borraría la configuración actual.
    mutate: (v) => api.put('tenant/settings', { name: v.name, defaultLocale: v.defaultLocale, supportedLocales: v.supportedLocales, settings: initial.settings }),
    onSuccess: () => { toast({ title: t('saved'), tone: 'success' }); router.refresh(); },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  const selected = watch('supportedLocales') ?? [];
  const msg = (m?: string) => (m === 'required' ? ta('fieldRequired') : m === 'localesRequired' || m === 'defaultNotSupported' ? t(m) : m);
  const toggle = (locale: Locale, on: boolean) => {
    const next = SUPPORTED_LOCALES.filter((l) => (l === locale ? on : selected.includes(l)));
    setValue('supportedLocales', next, { shouldDirty: true, shouldValidate: true });
  };
  return (
    <form onSubmit={onSubmit} noValidate className="grid max-w-xl gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="name" label={t('name')} error={msg(errors.name?.message)} required requiredLabel={tc('required')}>
        <Input id="name" autoComplete="organization" {...register('name')} />
      </Field>
      <Field htmlFor="defaultLocale" label={t('defaultLocale')} error={msg(errors.defaultLocale?.message)}>
        <Select id="defaultLocale" value={watch('defaultLocale')} onValueChange={(v) => setValue('defaultLocale', asLocale(v), { shouldDirty: true, shouldValidate: true })}
          options={SUPPORTED_LOCALES.map((l) => ({ value: l, label: LOCALE_NAMES[l] }))} />
      </Field>
      <fieldset className="grid gap-5" aria-describedby={errors.supportedLocales ? 'supportedLocales-error' : undefined}>
        <legend className="mb-4 text-sm font-medium text-fg-default">{t('supportedLocales')}</legend>
        {SUPPORTED_LOCALES.map((l) => (
          <Checkbox key={l} id={`locale-${l}`} label={LOCALE_NAMES[l]} checked={selected.includes(l)} onCheckedChange={(on) => toggle(l, on)} />
        ))}
        {errors.supportedLocales ? <FormMessage id="supportedLocales-error" tone="error">{msg(errors.supportedLocales.message)}</FormMessage> : null}
      </fieldset>
      <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
    </form>
  );
}
