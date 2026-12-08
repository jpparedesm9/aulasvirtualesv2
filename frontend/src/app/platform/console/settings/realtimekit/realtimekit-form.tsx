'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useMemo, useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, CopyField, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { RealtimeKitSettings, RealtimeKitTestResult, SettingView } from '@/lib/api/types';

type FieldName = 'accountId' | 'appId' | 'apiToken' | 'inboxBucket' | 'inboxAccessKey' | 'inboxSecretKey' | 'presetHost' | 'presetParticipant';
type SecretName = 'apiToken' | 'inboxAccessKey' | 'inboxSecretKey';
type Values = Record<FieldName, string>;

/** Same rules as the backend's `SettingRegistry` (RTK_*); blank is always valid (clears a value or keeps a secret). */
const HEX32 = /^[0-9a-fA-F]{32}$/;
const UUID = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;
const BUCKET = /^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$/;
const PRESET = /^[A-Za-z0-9_.-]{1,64}$/;
const SECRET = /^\S{1,512}$/;

const optional = (re: RegExp, message: string) => z.string().check(z.trim(), z.refine((v) => v === '' || re.test(v), message));
const buildSchema = (m: Record<'accountId' | 'appId' | 'bucket' | 'preset' | 'secret', string>) => z.object({
  accountId: optional(HEX32, m.accountId), appId: optional(UUID, m.appId), apiToken: optional(SECRET, m.secret),
  inboxBucket: optional(BUCKET, m.bucket), inboxAccessKey: optional(SECRET, m.secret), inboxSecretKey: optional(SECRET, m.secret),
  presetHost: optional(PRESET, m.preset), presetParticipant: optional(PRESET, m.preset),
});

const KEY_OF: Record<FieldName, string> = {
  accountId: 'account_id', appId: 'app_id', apiToken: 'api_token', inboxBucket: 'inbox_bucket', inboxAccessKey: 'inbox_access_key',
  inboxSecretKey: 'inbox_secret_key', presetHost: 'preset_host', presetParticipant: 'preset_participant',
};
const FIELD_OF_KEY = Object.fromEntries(Object.entries(KEY_OF).map(([name, key]) => [`meetings.realtimekit.${key}`, name as FieldName])) as Record<string, FieldName>;

/** Non-secrets are always sent (blank = clear); secrets only if typed (blank = keep). */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = {
    accountId: v.accountId, appId: v.appId, inboxBucket: v.inboxBucket, presetHost: v.presetHost, presetParticipant: v.presetParticipant,
  };
  if (v.apiToken) body.apiToken = v.apiToken;
  if (v.inboxAccessKey) body.inboxAccessKey = v.inboxAccessKey;
  if (v.inboxSecretKey) body.inboxSecretKey = v.inboxSecretKey;
  return body;
}

/** The 422 carries in `field` the key of the failed setting: it is mapped to the matching form field. */
function fieldOf(e: unknown): FieldName | null {
  return isApiError(e) && e.status === 422 && e.problem?.field ? (FIELD_OF_KEY[e.problem.field] ?? null) : null;
}

const field = (fields: SettingView[], name: FieldName) => fields.find((f) => f.key === `meetings.realtimekit.${KEY_OF[name]}`);

/** "Reuniones (RealtimeKit)" screen (spec 2026-11-03 section 6): encrypted settings, test, status and webhook. The inbox fields are optional. */
export function RealtimeKitForm({ initial }: { initial: RealtimeKitSettings }) {
  const t = useTranslations('platformRealtimeKit');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<RealtimeKitTestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const schema = useMemo(() => buildSchema({ accountId: t('errAccountId'), appId: t('errAppId'), bucket: t('errBucket'), preset: t('errPreset'), secret: t('errSecret') }), [t]);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      accountId: field(initial.fields, 'accountId')?.value ?? '', appId: field(initial.fields, 'appId')?.value ?? '', apiToken: '',
      inboxBucket: field(initial.fields, 'inboxBucket')?.value ?? '', inboxAccessKey: '', inboxSecretKey: '',
      presetHost: field(initial.fields, 'presetHost')?.value ?? '', presetParticipant: field(initial.fields, 'presetParticipant')?.value ?? '',
    },
    mutate: async (v) => {
      try {
        return await api.put<RealtimeKitSettings>('platform/settings/realtimekit', toBody(v));
      } catch (e) {
        const name = fieldOf(e);
        // useApiForm distributes `fieldErrors` per field: the error is rebuilt with the 422's field.
        if (name && isApiError(e)) throw new ApiError(e.status, e.code, e.message, { [name]: e.message }, e.problem);
        throw e;
      }
    },
    onSuccess: () => {
      form.resetField('apiToken'); form.resetField('inboxAccessKey'); form.resetField('inboxSecretKey');
      toast({ title: t('saved'), tone: 'success' });
      setResult(null);
      router.refresh();
    },
  });
  const { register, formState: { errors } } = form;
  // A "Probar" result stops being valid as soon as any form value changes.
  useEffect(() => {
    const sub = form.watch(() => setResult(null));
    return () => sub.unsubscribe();
  }, [form]);

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      setResult(await api.post<RealtimeKitTestResult>('platform/settings/realtimekit/test', toBody(form.getValues())));
    } catch (e) {
      const name = fieldOf(e);
      if (name && isApiError(e)) form.setError(name, { message: e.message });
      else toast({ title: e instanceof Error && e.message ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(false);
    }
  };

  const secret = (name: SecretName) => {
    const f = field(initial.fields, name);
    return (
      <Field htmlFor={name} label={t(name)} help={f?.set ? t('secretKeep') : t('secretMissing')} error={errors[name]?.message}>
        <Input id={name} type="password" autoComplete="new-password" placeholder={f?.set ? `••••${f.last4 ?? ''}` : ''} {...register(name)} />
      </Field>
    );
  };
  const text = (name: Exclude<FieldName, SecretName>, help: boolean) => (
    <Field htmlFor={name} label={t(name)} help={help ? t(`${name}Help` as 'accountIdHelp') : undefined} error={errors[name]?.message}>
      <Input id={name} autoComplete="off" {...register(name)} />
    </Field>
  );

  // `inboxOk` is null (or absent) when no inbox bucket is configured: nothing was probed, so it neither passes nor fails the test.
  const inboxOk = result?.inboxOk ?? null;
  const ok = result ? result.apiOk && inboxOk !== false : false;
  const lines: [boolean, string][] = result
    ? [[result.apiOk, t(result.apiOk ? 'testApiOk' : 'testApiFail')], ...(inboxOk === null ? [] : [[inboxOk, t(inboxOk ? 'testInboxOk' : 'testInboxFail')] as [boolean, string]])]
    : [];
  return (
    <div className="grid max-w-2xl gap-9">
      {!initial.configured ? <Alert tone="warning">{t('notConfigured')}</Alert> : null}

      <Card>
        <CardHeader><CardTitle id="rtk-status-title">{t('statusTitle')}</CardTitle></CardHeader>
        <CardContent>
          <ul aria-labelledby="rtk-status-title" className="grid gap-3 text-sm">
            <li className="flex flex-wrap items-center gap-3">
              <Badge tone={initial.configured ? 'success' : 'neutral'}>{t(initial.configured ? 'statusOk' : 'statusPending')}</Badge>
              <span className="min-w-0 text-fg-primary">{t(initial.configured ? 'statusConfigured' : 'statusNotConfigured')}</span>
            </li>
          </ul>
        </CardContent>
      </Card>

      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <fieldset className="grid gap-7">
          <legend className="mb-5 text-base font-semibold text-fg-primary">{t('groupApi')}</legend>
          {text('accountId', true)}
          {text('appId', true)}
          {secret('apiToken')}
          {text('presetHost', true)}
          {text('presetParticipant', true)}
        </fieldset>
        <fieldset className="grid gap-7">
          <legend className="mb-5 text-base font-semibold text-fg-primary">{t('groupInbox')}</legend>
          {text('inboxBucket', true)}
          {secret('inboxAccessKey')}
          {secret('inboxSecretKey')}
        </fieldset>
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing} onClick={runTest}>{t('test')}</Button>
        </div>
        <p className="text-sm text-fg-muted">{t('testHelp')}</p>
        <div data-testid="rtk-test-result" aria-live="polite" className="grid gap-3">
          {result ? (
            <>
              <Alert tone={ok ? 'success' : 'danger'}>
                {ok ? t('testOk') : t('testFailed')}
                {result.error ? <span className="mt-1 block">{t(`errors.${result.error}`)}</span> : null}
              </Alert>
              <ul className="grid gap-2 text-sm">
                {lines.map(([pass, label]) => (
                  <li key={label} className="flex flex-wrap items-center gap-3">
                    <Badge tone={pass ? 'success' : 'danger'}>{t(pass ? 'resultOk' : 'resultFail')}</Badge>
                    <span className="min-w-0 text-fg-primary">{label}</span>
                  </li>
                ))}
              </ul>
            </>
          ) : null}
        </div>
      </form>

      <Card>
        <CardHeader><CardTitle>{t('inboxTitle')}</CardTitle><CardDescription>{t('inboxBody')}</CardDescription></CardHeader>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('costTitle')}</CardTitle><CardDescription>{t('costBody')}</CardDescription></CardHeader>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('webhookTitle')}</CardTitle><CardDescription>{t('webhookBody')}</CardDescription></CardHeader>
        <CardContent>
          {initial.webhookUrl
            ? <CopyField label={t('webhookLabel')} value={initial.webhookUrl} copyLabel={t('copy')} copiedLabel={t('copied')} />
            : <p className="text-sm text-fg-muted">{t('webhookUnknown')}</p>}
        </CardContent>
      </Card>
    </div>
  );
}
