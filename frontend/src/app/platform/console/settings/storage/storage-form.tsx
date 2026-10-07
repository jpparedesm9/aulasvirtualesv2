'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import type { SettingView, StorageSettings, StorageTestResult } from '@/lib/api/types';

const schema = z.object({
  endpoint: z.string().check(z.trim(), z.maxLength(300)),
  region: z.string().check(z.trim(), z.maxLength(32)),
  bucket: z.string().check(z.trim(), z.maxLength(63)),
  publicBaseUrl: z.string().check(z.trim(), z.maxLength(300)),
  accessKey: z.string().check(z.trim(), z.maxLength(256)),
  secretKey: z.string().check(z.trim(), z.maxLength(256)),
});
type Values = z.output<typeof schema>;

/** Los no secretos se envían siempre (en blanco = borrar); los secretos solo si se escribieron (en blanco = conservar el guardado). */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = { endpoint: v.endpoint, region: v.region, bucket: v.bucket, publicBaseUrl: v.publicBaseUrl };
  if (v.accessKey) body.accessKey = v.accessKey;
  if (v.secretKey) body.secretKey = v.secretKey;
  return body;
}

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);
const plain = (fields: SettingView[], key: string) => field(fields, key)?.value ?? '';

export interface StorageFormProps { initial: StorageSettings; origins: string }

export function StorageForm({ initial, origins }: StorageFormProps) {
  const t = useTranslations('platformStorage');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<StorageTestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [preparing, setPreparing] = useState(false);
  const access = field(initial.fields, 'storage.r2.access_key');
  const secret = field(initial.fields, 'storage.r2.secret_key');

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      endpoint: plain(initial.fields, 'storage.r2.endpoint'), region: plain(initial.fields, 'storage.r2.region'),
      bucket: plain(initial.fields, 'storage.r2.bucket'), publicBaseUrl: plain(initial.fields, 'storage.r2.public_base_url'),
      accessKey: '', secretKey: '',
    },
    mutate: (v) => api.put<StorageSettings>('platform/settings/storage', toBody(v)),
    onSuccess: () => { form.resetField('accessKey'); form.resetField('secretKey'); toast({ title: t('saved'), tone: 'success' }); setResult(null); router.refresh(); },
  });
  const { register, formState: { errors } } = form;

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      setResult(await api.post<StorageTestResult>('platform/settings/storage/test', toBody(form.getValues())));
    } catch (e) {
      toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(false);
    }
  };

  const prepare = async () => {
    setPreparing(true);
    try {
      const r = await api.post<{ cors: string }>('platform/settings/storage/prepare');
      toast({ title: t(r.cors === 'wildcard' ? 'preparedWildcard' : 'prepared'), tone: 'success' });
    } catch (e) {
      toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setPreparing(false);
    }
  };

  const copy = async () => {
    await navigator.clipboard.writeText(origins);
    toast({ title: t('copied'), tone: 'success' });
  };

  return (
    <div className="grid max-w-2xl gap-9">
      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="endpoint" label={t('endpoint')} help={t('endpointHelp')} error={errors.endpoint?.message}>
          <Input id="endpoint" inputMode="url" autoComplete="off" {...register('endpoint')} />
        </Field>
        <Field htmlFor="region" label={t('region')} help={t('regionHelp')} error={errors.region?.message}>
          <Input id="region" autoComplete="off" {...register('region')} />
        </Field>
        <Field htmlFor="bucket" label={t('bucket')} error={errors.bucket?.message}>
          <Input id="bucket" autoComplete="off" {...register('bucket')} />
        </Field>
        <Field htmlFor="publicBaseUrl" label={t('publicBaseUrl')} help={t('publicBaseUrlHelp')} error={errors.publicBaseUrl?.message}>
          <Input id="publicBaseUrl" inputMode="url" autoComplete="off" {...register('publicBaseUrl')} />
        </Field>
        <Field htmlFor="accessKey" label={t('accessKey')} help={access?.set ? t('secretKeep') : t('secretMissing')} error={errors.accessKey?.message}>
          <Input id="accessKey" type="password" autoComplete="new-password" placeholder={access?.set ? `••••${access.last4 ?? ''}` : ''} {...register('accessKey')} />
        </Field>
        <Field htmlFor="secretKey" label={t('secretKey')} help={secret?.set ? t('secretKeep') : t('secretMissing')} error={errors.secretKey?.message}>
          <Input id="secretKey" type="password" autoComplete="new-password" placeholder={secret?.set ? `••••${secret.last4 ?? ''}` : ''} {...register('secretKey')} />
        </Field>
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing} onClick={runTest}>{t('test')}</Button>
          <Button type="button" variant="secondary" loading={preparing} onClick={prepare}>{t('prepare')}</Button>
        </div>
        {result ? (
          <Alert tone={result.ok ? 'success' : 'danger'}>
            {result.ok ? t('testOk', { ms: result.elapsedMs }) : t('testFailed', { step: result.step, message: result.message })}
          </Alert>
        ) : null}
      </form>

      <Card>
        <CardHeader>
          <CardTitle>{t('originsTitle')}</CardTitle>
          <CardDescription>{t('originsBody')}</CardDescription>
        </CardHeader>
        <CardContent>
          {origins ? (
            <div className="flex flex-wrap items-center gap-4">
              <code className="break-all rounded-sm bg-bg-sunken px-4 py-2 text-sm text-fg-primary">{origins}</code>
              <Button type="button" variant="secondary" size="sm" onClick={copy}>{t('copy')}</Button>
            </div>
          ) : <p className="text-fg-muted">{t('originsEmpty')}</p>}
        </CardContent>
      </Card>
    </div>
  );
}
