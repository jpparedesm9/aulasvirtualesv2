'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, useSyncExternalStore } from 'react';
import * as z from 'zod/mini';
import type { ReactNode } from 'react';
import { Alert, Badge, Button, Card, CardContent, CardHeader, CardTitle, CopyField, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import type { SsoProviderCode, SsoSettings, SsoTestResult } from '@/lib/api/types';

const schema = z.object({
  googleClientId: z.string().check(z.trim(), z.maxLength(256)),
  googleClientSecret: z.string().check(z.trim(), z.maxLength(512)),
  microsoftClientId: z.string().check(z.trim(), z.maxLength(256)),
  microsoftClientSecret: z.string().check(z.trim(), z.maxLength(512)),
  microsoftSecretExpiresAt: z.string().check(z.trim(), z.maxLength(10)),
});
type Values = z.output<typeof schema>;

/** Los no secretos se envían siempre (en blanco = borrar); los secretos solo si se escribieron (en blanco = conservar). */
function toBody(v: Values) {
  return {
    google: { clientId: v.googleClientId, ...(v.googleClientSecret ? { clientSecret: v.googleClientSecret } : {}) },
    microsoft: {
      clientId: v.microsoftClientId, secretExpiresAt: v.microsoftSecretExpiresAt,
      ...(v.microsoftClientSecret ? { clientSecret: v.microsoftClientSecret } : {}),
    },
  };
}

/** Pantalla «Inicio de sesión»: credenciales cifradas de las apps de Google y Microsoft, aviso de vencimiento y prueba por proveedor. */
export function SsoForm({ initial }: { initial: SsoSettings }) {
  const t = useTranslations('platformSso');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [results, setResults] = useState<Partial<Record<SsoProviderCode, SsoTestResult>>>({});
  const [testing, setTesting] = useState<SsoProviderCode | null>(null);
  // El origen solo existe en el navegador: el servidor y la hidratación usan '' y luego se ve el URI.
  const origin = useSyncExternalStore(() => () => {}, () => window.location.origin, () => '');

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      googleClientId: initial.google.clientId, googleClientSecret: '',
      microsoftClientId: initial.microsoft.clientId, microsoftClientSecret: '', microsoftSecretExpiresAt: initial.microsoft.secretExpiresAt ?? '',
    },
    mutate: (v) => api.put<SsoSettings>('platform/settings/sso', toBody(v)),
    onSuccess: () => {
      form.resetField('googleClientSecret'); form.resetField('microsoftClientSecret');
      toast({ title: t('saved'), tone: 'success' });
      setResults({});
      router.refresh();
    },
  });
  const { register, formState: { errors } } = form;

  const runTest = async (provider: SsoProviderCode) => {
    setTesting(provider);
    try {
      const result = await api.post<SsoTestResult>('platform/settings/sso/test', { provider });
      setResults((r) => ({ ...r, [provider]: result }));
    } catch (e) {
      toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(null);
    }
  };

  const secretField = (name: 'googleClientSecret' | 'microsoftClientSecret', set: boolean) => (
    <Field htmlFor={name} label={t('clientSecret')} help={set ? t('secretKeep') : t('secretMissing')} error={errors[name]?.message}>
      <Input id={name} type="password" autoComplete="new-password" placeholder={set ? '••••••••' : ''} {...register(name)} />
    </Field>
  );

  const providerCard = (provider: SsoProviderCode, configured: boolean, fields: ReactNode) => {
    const name = t(provider === 'google' ? 'googleTitle' : 'microsoftTitle');
    const result = results[provider];
    return (
      <Card>
        <CardHeader>
          <CardTitle id={`sso-${provider}-title`}>{name}</CardTitle>
          <Badge tone={configured ? 'success' : 'neutral'}>{t(configured ? 'statusConfigured' : 'statusPending')}</Badge>
        </CardHeader>
        <CardContent>
          <div role="group" aria-labelledby={`sso-${provider}-title`} className="grid gap-7">
            {fields}
            {origin ? (
              <CopyField label={t('redirectLabel')} value={`${origin}/sso/callback/${provider}`} copyLabel={t('copy')} copiedLabel={t('copied')} />
            ) : null}
            <p className="text-sm text-fg-muted">{t('redirectHelp', { provider: name })}</p>
            <div>
              <Button type="button" variant="secondary" loading={testing === provider} onClick={() => runTest(provider)}>
                {t(provider === 'google' ? 'testGoogle' : 'testMicrosoft')}
              </Button>
            </div>
            {result ? <Alert tone={result.ok ? 'success' : 'danger'}>{t(result.ok ? 'testOk' : 'testFailed', { provider: name, detail: result.detail })}</Alert> : null}
          </div>
        </CardContent>
      </Card>
    );
  };

  const expires = initial.microsoft.secretExpiresAt;
  const expired = expires !== null && expires < new Date().toISOString().slice(0, 10);

  return (
    <form onSubmit={onSubmit} noValidate className="grid max-w-2xl gap-9">
      {initial.microsoft.expiresSoon && expires ? <Alert tone="warning">{t(expired ? 'expired' : 'expiresSoon', { date: expires })}</Alert> : null}
      {formError ? <Alert tone="danger">{formError}</Alert> : null}

      {providerCard('google', initial.google.clientId !== '' && initial.google.secretSet, (
        <>
          <Field htmlFor="googleClientId" label={t('clientId')} error={errors.googleClientId?.message}>
            <Input id="googleClientId" autoComplete="off" {...register('googleClientId')} />
          </Field>
          {secretField('googleClientSecret', initial.google.secretSet)}
        </>
      ))}

      {providerCard('microsoft', initial.microsoft.clientId !== '' && initial.microsoft.secretSet, (
        <>
          <Field htmlFor="microsoftClientId" label={t('clientId')} error={errors.microsoftClientId?.message}>
            <Input id="microsoftClientId" autoComplete="off" {...register('microsoftClientId')} />
          </Field>
          {secretField('microsoftClientSecret', initial.microsoft.secretSet)}
          <Field htmlFor="microsoftSecretExpiresAt" label={t('secretExpiresAt')} help={t('secretExpiresAtHelp')} error={errors.microsoftSecretExpiresAt?.message}>
            <Input id="microsoftSecretExpiresAt" type="date" autoComplete="off" {...register('microsoftSecretExpiresAt')} />
          </Field>
        </>
      ))}

      <div className="flex flex-wrap items-center gap-4">
        <Button type="submit" loading={pending}>{t('save')}</Button>
      </div>
      <p className="text-sm text-fg-muted">{t('testHelp')}</p>
    </form>
  );
}
