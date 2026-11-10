'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import * as z from 'zod/mini';
import { Alert, Button, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import type { AccessibilitySettings } from '@/lib/api/types';

const schema = z.object({ contactEmail: z.string().check(z.trim(), z.maxLength(254)) });

/** Pantalla «Accesibilidad» del portal: el correo de contacto de la declaración pública. En blanco la borra y la declaración deja de mostrarse. */
export function AccessibilityForm({ initial }: { initial: AccessibilitySettings }) {
  const t = useTranslations('platform');
  const te = useTranslations('errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const router = useRouter();
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: { contactEmail: initial.contactEmail ?? '' },
    mutate: (v) => api.put<AccessibilitySettings>('platform/settings/accessibility', { contactEmail: v.contactEmail }),
    onSuccess: () => {
      toast({ title: t('accessibilitySaved'), tone: 'success' });
      router.refresh();
    },
  });
  const { register, formState: { errors } } = form;
  return (
    <form onSubmit={onSubmit} noValidate className="grid max-w-2xl gap-7">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Field htmlFor="contactEmail" label={t('accessibilityEmail')} help={t('accessibilityEmailHelp')} error={errors.contactEmail?.message}>
        <Input id="contactEmail" type="email" autoComplete="off" {...register('contactEmail')} />
      </Field>
      <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
    </form>
  );
}
