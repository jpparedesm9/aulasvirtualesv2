'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, RadioGroup, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { MailProvider, MailSettings, MailTestResult, SettingView } from '@/lib/api/types';

const schema = z.object({
  provider: z.enum(['cloudflare', 'brevo', 'log']),
  fromAddress: z.string().check(z.trim(), z.maxLength(254)),
  fromName: z.string().check(z.trim(), z.maxLength(100)),
  replyTo: z.string().check(z.trim(), z.maxLength(254)),
  brevoApiKey: z.string().check(z.trim(), z.maxLength(256)),
  cloudflareAccountId: z.string().check(z.trim(), z.maxLength(64)),
  cloudflareApiToken: z.string().check(z.trim(), z.maxLength(256)),
});
type Values = z.output<typeof schema>;

/** Remitente propuesto cuando aún no hay ninguno guardado. */
const DEFAULT_FROM_ADDRESS = 'noreply@aulasvirtuales.cloud';

/** Los no secretos se envían siempre (en blanco = borrar); las claves solo si se escribieron (en blanco = conservar). */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = {
    provider: v.provider, fromAddress: v.fromAddress, fromName: v.fromName, replyTo: v.replyTo, cloudflareAccountId: v.cloudflareAccountId,
  };
  if (v.brevoApiKey) body.brevoApiKey = v.brevoApiKey;
  if (v.cloudflareApiToken) body.cloudflareApiToken = v.cloudflareApiToken;
  return body;
}

const FIELD_OF_KEY: Record<string, keyof Values> = {
  'mail.provider': 'provider', 'mail.from_address': 'fromAddress', 'mail.from_name': 'fromName', 'mail.reply_to': 'replyTo', 'mail.brevo.api_key': 'brevoApiKey',
  'mail.cloudflare.account_id': 'cloudflareAccountId', 'mail.cloudflare.api_token': 'cloudflareApiToken',
};

const PROVIDER_LABEL = { cloudflare: 'providerCloudflare', brevo: 'providerBrevo', log: 'providerLog' } as const;

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);

/**
 * Pantalla «Correo» del portal: proveedor intercambiable (Cloudflare Email Sending por defecto, Brevo o solo registro), remitente,
 * prueba de conexión y correo de prueba. Sin proveedor guardado se propone Cloudflare y el remitente noreply@aulasvirtuales.cloud.
 */
export function MailForm({ initial }: { initial: MailSettings }) {
  const t = useTranslations('platformMail');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<MailTestResult | null>(null);
  const [testing, setTesting] = useState<'test' | 'send' | null>(null);
  const [sendTo, setSendTo] = useState('');
  const [sendToError, setSendToError] = useState<string | null>(null);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      provider: field(initial.fields, 'mail.provider')?.set ? initial.provider : 'cloudflare',
      fromAddress: field(initial.fields, 'mail.from_address')?.value ?? DEFAULT_FROM_ADDRESS,
      fromName: field(initial.fields, 'mail.from_name')?.value ?? '',
      replyTo: field(initial.fields, 'mail.reply_to')?.value ?? '',
      brevoApiKey: '',
      cloudflareAccountId: field(initial.fields, 'mail.cloudflare.account_id')?.value ?? '',
      cloudflareApiToken: '',
    },
    // Un 422 con `missing` (proveedor incompleto) se reparte por campo, como los errores de validación.
    mutate: (v) => api.put<MailSettings>('platform/settings/mail', toBody(v)).catch((e: unknown) => {
      const missing = isApiError(e) ? (e.problem as { missing?: unknown } | undefined)?.missing : undefined;
      if (isApiError(e) && Array.isArray(missing)) {
        const fieldErrors: Record<string, string> = {};
        for (const k of missing) if (typeof k === 'string' && FIELD_OF_KEY[k]) fieldErrors[FIELD_OF_KEY[k]] = t('required');
        throw new ApiError(e.status, e.code, e.message, fieldErrors, e.problem);
      }
      throw e;
    }),
    onSuccess: () => {
      form.resetField('brevoApiKey');
      form.resetField('cloudflareApiToken');
      toast({ title: t('saved'), tone: 'success' });
      setResult(null);
      router.refresh();
    },
  });
  const { register, formState: { errors } } = form;
  const provider = form.watch('provider') as MailProvider;
  // Un resultado de «Probar» deja de valer en cuanto cambia cualquier valor del formulario.
  useEffect(() => {
    const sub = form.watch(() => setResult(null));
    return () => sub.unsubscribe();
  }, [form]);

  const runTest = async (mode: 'test' | 'send') => {
    setTesting(mode);
    setResult(null);
    setSendToError(null);
    try {
      const body: Record<string, unknown> = { settings: toBody(form.getValues()) };
      if (mode === 'send') body.sendTo = sendTo.trim();
      setResult(await api.post<MailTestResult>('platform/settings/mail/test', body));
    } catch (e) {
      if (mode === 'send' && isApiError(e) && e.status === 422) setSendToError(t('sendToInvalid'));
      else toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(null);
    }
  };

  const keySaved = field(initial.fields, 'mail.brevo.api_key');
  const tokenSaved = field(initial.fields, 'mail.cloudflare.api_token');
  const guide = provider === 'brevo' ? 'brevoGuide' : 'cloudflareGuide';
  const missingLabels = initial.missing.map((k) => t(FIELD_OF_KEY[k] ?? 'provider'));

  return (
    <div className="grid max-w-2xl gap-9">
      {initial.provider === 'log' ? <Alert tone="warning">{t('logOnly')}</Alert> : null}
      {initial.missing.length > 0 ? <Alert tone="danger">{t('incomplete', { fields: missingLabels.join(', ') })}</Alert> : null}

      <Card>
        <CardHeader><CardTitle id="mail-status-title">{t('statusTitle')}</CardTitle></CardHeader>
        <CardContent>
          <ul aria-labelledby="mail-status-title" className="grid gap-3 text-sm">
            <li className="flex flex-wrap items-center gap-3">
              <Badge tone={initial.configured ? 'success' : 'neutral'}>{t(initial.configured ? 'statusOk' : 'statusPending')}</Badge>
              <span className="min-w-0 text-fg-primary">
                {initial.provider === 'log' ? t('statusLogOnly') : t('statusSending', { provider: t(PROVIDER_LABEL[initial.provider]) })}
              </span>
            </li>
          </ul>
        </CardContent>
      </Card>

      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <fieldset className="grid gap-3">
          <legend id="mail-provider-label" className="mb-3 text-sm font-medium text-fg-primary">{t('provider')}</legend>
          <RadioGroup aria-labelledby="mail-provider-label" value={provider}
            onValueChange={(v) => form.setValue('provider', v as MailProvider, { shouldDirty: true })}
            options={[
              { value: 'cloudflare', label: t('providerCloudflare'), description: t('providerCloudflareHelp') },
              { value: 'brevo', label: t('providerBrevo'), description: t('providerBrevoHelp') },
              { value: 'log', label: t('providerLog'), description: t('providerLogHelp') },
            ]} />
        </fieldset>
        <Field htmlFor="fromAddress" label={t('fromAddress')} help={t('fromAddressHelp')} error={errors.fromAddress?.message}>
          <Input id="fromAddress" type="email" autoComplete="off" {...register('fromAddress')} />
        </Field>
        <Field htmlFor="fromName" label={t('fromName')} help={t('fromNameHelp')} error={errors.fromName?.message}>
          <Input id="fromName" autoComplete="off" {...register('fromName')} />
        </Field>
        <Field htmlFor="replyTo" label={t('replyTo')} help={t('replyToHelp')} error={errors.replyTo?.message}>
          <Input id="replyTo" type="email" autoComplete="off" {...register('replyTo')} />
        </Field>
        {provider === 'cloudflare' ? (
          <>
            <Field htmlFor="cloudflareAccountId" label={t('cloudflareAccountId')} help={t('cloudflareAccountIdHelp')} error={errors.cloudflareAccountId?.message}>
              <Input id="cloudflareAccountId" autoComplete="off" spellCheck={false} {...register('cloudflareAccountId')} />
            </Field>
            <Field htmlFor="cloudflareApiToken" label={t('cloudflareApiToken')} help={tokenSaved?.set ? t('secretKeep') : t('secretMissing')} error={errors.cloudflareApiToken?.message}>
              <Input id="cloudflareApiToken" type="password" autoComplete="new-password" placeholder={tokenSaved?.set ? `••••${tokenSaved.last4 ?? ''}` : ''} {...register('cloudflareApiToken')} />
            </Field>
          </>
        ) : null}
        {provider === 'brevo' ? (
          <Field htmlFor="brevoApiKey" label={t('brevoApiKey')} help={keySaved?.set ? t('secretKeep') : t('secretMissing')} error={errors.brevoApiKey?.message}>
            <Input id="brevoApiKey" type="password" autoComplete="new-password" placeholder={keySaved?.set ? `••••${keySaved.last4 ?? ''}` : ''} {...register('brevoApiKey')} />
          </Field>
        ) : null}
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing === 'test'} disabled={testing !== null} onClick={() => runTest('test')}>{t('test')}</Button>
        </div>
        <p className="text-sm text-fg-muted">{t('testHelp')}</p>
        <Field htmlFor="sendTo" label={t('sendTo')} help={t('sendToHelp')} error={sendToError ?? undefined}>
          <Input id="sendTo" type="email" autoComplete="email" value={sendTo} onChange={(e) => { setSendTo(e.target.value); setSendToError(null); }} />
        </Field>
        <div>
          <Button type="button" variant="secondary" loading={testing === 'send'} disabled={testing !== null || sendTo.trim() === ''} onClick={() => runTest('send')}>
            {t('sendTest')}
          </Button>
        </div>
        {result ? (
          <Alert tone={result.ok ? 'success' : 'danger'}>
            {result.ok ? t('testOk', { ms: result.elapsedMs, message: result.message }) : t('testFailed', { step: result.step, message: result.message })}
          </Alert>
        ) : null}
      </form>

      <Card>
        <CardHeader><CardTitle>{t(`${guide}.title`)}</CardTitle><CardDescription>{t(`${guide}.body`)}</CardDescription></CardHeader>
        <CardContent>
          <ol aria-label={t(`${guide}.list`)} className="grid list-decimal gap-3 pl-6 text-sm text-fg-primary">
            {(['step1', 'step2', 'step3', 'step4', 'step5'] as const).map((k) => <li key={k}>{t(`${guide}.${k}`)}</li>)}
          </ol>
        </CardContent>
      </Card>
    </div>
  );
}
