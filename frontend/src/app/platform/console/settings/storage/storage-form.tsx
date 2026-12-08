'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { AlertTriangle, CheckCircle2, XCircle } from 'lucide-react';
import { useId, useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, Switch, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { ApiError, isApiError } from '@/lib/api/problem';
import type { SettingView, StorageProbeResult, StorageProbeStep, StorageSettings } from '@/lib/api/types';

const schema = z.object({
  endpoint: z.string().check(z.trim(), z.maxLength(300)),
  region: z.string().check(z.trim(), z.maxLength(32)),
  bucket: z.string().check(z.trim(), z.maxLength(63)),
  publicBaseUrl: z.string().check(z.trim(), z.maxLength(300)),
  accessKey: z.string().check(z.trim(), z.maxLength(256)),
  secretKey: z.string().check(z.trim(), z.maxLength(256)),
});
type Values = z.output<typeof schema>;

/**
 * Function: toBody
 *
 * Builds the request body shared by save and test. Non-secret values are always sent (blank = clear them); secrets only when typed
 * (blank = keep the saved one). The path-style setting is always sent as `on` or `off`.
 *
 * Parameters:
 *
 *    v - Validated form values.
 *    pathStyle - Whether the path-style switch is on.
 *
 * Returns:
 *
 *    The JSON body.
 */
function toBody(v: Values, pathStyle: boolean): Record<string, string> {
  const body: Record<string, string> = { endpoint: v.endpoint, region: v.region, bucket: v.bucket, publicBaseUrl: v.publicBaseUrl, pathStyle: pathStyle ? 'on' : 'off' };
  if (v.accessKey) body.accessKey = v.accessKey;
  if (v.secretKey) body.secretKey = v.secretKey;
  return body;
}

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);
const plain = (fields: SettingView[], key: string) => field(fields, key)?.value ?? '';

/** Tone, icon and label key of each probe outcome; the state is always shown as icon plus text, never colour alone. */
const OUTCOME = {
  OK: { tone: 'success', Icon: CheckCircle2, color: 'text-status-success-fg' },
  FAILED: { tone: 'danger', Icon: XCircle, color: 'text-status-danger-fg' },
  UNSUPPORTED: { tone: 'warning', Icon: AlertTriangle, color: 'text-status-warning-fg' },
} as const;

export interface StorageFormProps { initial: StorageSettings; origins: string }

function ProbeRow({ step, label }: { step: StorageProbeStep; label: string }) {
  const t = useTranslations('platformStorage');
  const { tone, Icon, color } = OUTCOME[step.outcome];
  const state = step.outcome === 'OK' ? t('stepOk')
    : step.outcome === 'UNSUPPORTED' ? t('stepUnsupported')
    : step.message ? t('stepFailed', { message: step.message }) : t('stepFailedNoMessage');
  return (
    <li data-step={step.step} data-tone={tone} className="flex items-start gap-4 text-sm">
      <Icon className={`mt-0.5 size-icon shrink-0 ${color}`} strokeWidth={1.75} aria-hidden />
      <div className="grid gap-1">
        <p className="text-fg-default"><span className="font-medium text-fg-primary">{label}</span>: {state} <span className="text-fg-muted">({t('elapsed', { ms: step.elapsedMs })})</span></p>
        {step.step === 'conditional-put' && step.outcome === 'UNSUPPORTED' ? <p className="text-status-warning-fg">{t('conditionalPutWarning')}</p> : null}
      </div>
    </li>
  );
}

export function StorageForm({ initial, origins }: StorageFormProps) {
  const t = useTranslations('platformStorage');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<StorageProbeResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [preparing, setPreparing] = useState(false);
  const pathStyleId = useId();
  // Unset means ON: path-style addressing is the safest default for S3-compatible providers.
  const [pathStyle, setPathStyle] = useState(plain(initial.fields, 'storage.r2.path_style') !== 'off');
  const access = field(initial.fields, 'storage.r2.access_key');
  const secret = field(initial.fields, 'storage.r2.secret_key');

  const stepLabel = (id: string) => (t.has(`steps.${id}`) ? t(`steps.${id}`) : id);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      endpoint: plain(initial.fields, 'storage.r2.endpoint'), region: plain(initial.fields, 'storage.r2.region'),
      bucket: plain(initial.fields, 'storage.r2.bucket'), publicBaseUrl: plain(initial.fields, 'storage.r2.public_base_url'),
      accessKey: '', secretKey: '',
    },
    mutate: async (v) => {
      try {
        return await api.put<StorageSettings>('platform/settings/storage', toBody(v, pathStyle));
      } catch (e) {
        // A 422 carrying the failed probe step: name the step (human label) instead of the raw backend detail.
        if (isApiError(e) && e.status === 422 && e.problem?.step) {
          throw new ApiError(e.status, e.code, t('saveRejected', { step: stepLabel(e.problem.step) }), e.fieldErrors, e.problem);
        }
        throw e;
      }
    },
    onSuccess: () => { form.resetField('accessKey'); form.resetField('secretKey'); toast({ title: t('saved'), tone: 'success' }); setResult(null); router.refresh(); },
  });
  const { register, formState: { errors } } = form;

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      setResult(await api.post<StorageProbeResult>('platform/settings/storage/test', toBody(form.getValues(), pathStyle)));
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
        <div className="grid gap-4">
          <Switch id={pathStyleId} checked={pathStyle} onCheckedChange={setPathStyle} label={t('pathStyle')} aria-describedby={`${pathStyleId}-help`} />
          <p id={`${pathStyleId}-help`} className="text-sm text-fg-muted">{t('pathStyleHelp')}</p>
        </div>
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
          <div className="grid gap-5">
            <Alert tone={result.ok ? 'success' : 'danger'}>
              {result.ok ? t('testOk', { ms: result.elapsedMs }) : t('testFailed')}
            </Alert>
            <ul className="grid gap-3">
              {result.steps.map((s) => <ProbeRow key={s.step} step={s} label={stepLabel(s.step)} />)}
            </ul>
          </div>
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
