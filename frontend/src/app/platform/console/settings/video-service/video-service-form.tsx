'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, CopyField, Field, Input, Select, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { OriginsSyncResult, SettingView, VideoServiceSettings, VideoServiceTestResult } from '@/lib/api/types';

const schema = z.object({
  apiBaseUrl: z.string().check(z.trim(), z.maxLength(512)),
  deliveryBaseUrl: z.string().check(z.trim(), z.maxLength(512)),
  projectId: z.string().check(z.trim(), z.maxLength(64)),
  apiKey: z.string().check(z.trim(), z.maxLength(300)),
  playbackSecret: z.string().check(z.trim(), z.maxLength(128)),
  webhookSecret: z.string().check(z.trim(), z.maxLength(300)),
  profile: z.string().check(z.trim(), z.maxLength(100)),
  analysis: z.enum(['default', 'on', 'off']),
  analysisLanguage: z.string().check(z.trim(), z.maxLength(16)),
});
type Values = z.output<typeof schema>;
type SecretName = 'apiKey' | 'playbackSecret' | 'webhookSecret';

/** Los no secretos se envían siempre (en blanco = borrar); los secretos solo si se escribieron (en blanco = conservar). `analysis` por defecto = en blanco (el servicio lo toma como activado). */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = {
    apiBaseUrl: v.apiBaseUrl, deliveryBaseUrl: v.deliveryBaseUrl, projectId: v.projectId, profile: v.profile,
    analysis: v.analysis === 'default' ? '' : v.analysis, analysisLanguage: v.analysisLanguage,
  };
  if (v.apiKey) body.apiKey = v.apiKey;
  if (v.playbackSecret) body.playbackSecret = v.playbackSecret;
  if (v.webhookSecret) body.webhookSecret = v.webhookSecret;
  return body;
}

const FIELD_OF_KEY: Record<string, keyof Values> = {
  api_base_url: 'apiBaseUrl', delivery_base_url: 'deliveryBaseUrl', project_id: 'projectId', api_key: 'apiKey',
  playback_secret: 'playbackSecret', webhook_secret: 'webhookSecret', profile: 'profile', analysis: 'analysis', analysis_language: 'analysisLanguage',
};
/** El 422 de /test llega como «media.videoservice.api_key: motivo»: se reparte por campo sin mostrar la clave interna. */
function fieldErrorsOf(e: unknown): Partial<Record<keyof Values, string>> {
  const out: Partial<Record<keyof Values, string>> = {};
  if (!isApiError(e)) return out;
  for (const m of e.message.matchAll(/media\.videoservice\.([a-z_]+): ([^;]+)/g)) {
    const name = FIELD_OF_KEY[m[1]!];
    if (name) out[name] = m[2]!.trim();
  }
  return out;
}

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === `media.videoservice.${key}`);

/** Pantalla «Servicio de vídeo» (spec 2026-10-27 §3.1): ajustes cifrados, prueba de conexión, orígenes permitidos, CORS y webhook. */
export function VideoServiceForm({ initial }: { initial: VideoServiceSettings }) {
  const t = useTranslations('platformVideoService');
  const te = useTranslations('errors');
  const format = useFormatter();
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<VideoServiceTestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [sync, setSync] = useState<OriginsSyncResult | null>(null);
  const [syncError, setSyncError] = useState<string | null>(null);
  const [syncing, setSyncing] = useState(false);

  const initialAnalysis = field(initial.fields, 'analysis')?.value;
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      apiBaseUrl: field(initial.fields, 'api_base_url')?.value ?? '', deliveryBaseUrl: field(initial.fields, 'delivery_base_url')?.value ?? '',
      projectId: field(initial.fields, 'project_id')?.value ?? '', apiKey: '', playbackSecret: '', webhookSecret: '',
      profile: field(initial.fields, 'profile')?.value ?? '', analysis: initialAnalysis === 'on' || initialAnalysis === 'off' ? initialAnalysis : 'default',
      analysisLanguage: field(initial.fields, 'analysis_language')?.value ?? '',
    },
    mutate: (v) => api.put<VideoServiceSettings>('platform/settings/video-service', toBody(v)),
    onSuccess: () => {
      form.resetField('apiKey'); form.resetField('playbackSecret'); form.resetField('webhookSecret');
      toast({ title: t('saved'), tone: 'success' });
      setResult(null);
      router.refresh();
    },
  });
  const { register, watch, setValue, formState: { errors } } = form;
  // Un resultado de «Probar» deja de valer en cuanto cambia cualquier valor del formulario.
  useEffect(() => {
    const sub = form.watch(() => setResult(null));
    return () => sub.unsubscribe();
  }, [form]);

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      setResult(await api.post<VideoServiceTestResult>('platform/settings/video-service/test', toBody(form.getValues())));
    } catch (e) {
      const byField = Object.entries(fieldErrorsOf(e));
      if (byField.length > 0) for (const [name, message] of byField) form.setError(name as keyof Values, { message });
      else toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(false);
    }
  };

  const runSync = async () => {
    setSyncing(true);
    setSync(null);
    setSyncError(null);
    try {
      setSync(await api.post<OriginsSyncResult>('platform/settings/video-service/sync-origins'));
      router.refresh();
    } catch (e) {
      setSyncError(e instanceof Error && e.message ? e.message : t('syncError'));
    } finally {
      setSyncing(false);
    }
  };

  const secret = (name: SecretName, key: string) => {
    const f = field(initial.fields, key);
    return (
      <Field htmlFor={name} label={t(name)} help={f?.set ? t('secretKeep') : t('secretMissing')} error={errors[name]?.message}>
        <Input id={name} type="password" autoComplete="new-password" placeholder={f?.set ? `••••${f.last4 ?? ''}` : ''} {...register(name)} />
      </Field>
    );
  };
  const text = (name: Exclude<keyof Values, SecretName | 'analysis'>, help?: boolean) => (
    <Field htmlFor={name} label={t(name)} help={help ? t(`${name}Help`) : undefined} error={errors[name]?.message}>
      <Input id={name} autoComplete="off" {...register(name)} />
    </Field>
  );

  const { origins } = initial;
  const originsLine = origins.known
    ? t('originsOk', { count: origins.count, max: origins.max, at: origins.syncedAt ? format.dateTime(new Date(origins.syncedAt), { dateStyle: 'medium', timeStyle: 'short' }) : '—' })
    : t('originsUnknown');

  return (
    <div className="grid max-w-2xl gap-9">
      {!initial.configured ? <Alert tone="warning">{t('notConfigured')}</Alert> : null}
      {initial.desiredOverflow ? (
        <Alert tone="danger">
          <strong className="block">{t('overflowTitle')}</strong>
          {t('overflowBody', { total: initial.desiredTotal, max: origins.max })}
        </Alert>
      ) : null}

      <Card>
        <CardHeader><CardTitle id="vs-status-title">{t('statusTitle')}</CardTitle></CardHeader>
        <CardContent>
          <ul aria-labelledby="vs-status-title" className="grid gap-3 text-sm">
            {([
              [initial.configured, t(initial.configured ? 'statusConfigured' : 'statusNotConfigured')],
              [initial.playbackReady, t(initial.playbackReady ? 'statusPlayback' : 'statusNoPlayback')],
              [initial.webhookReady, t(initial.webhookReady ? 'statusWebhook' : 'statusNoWebhook')],
              [origins.known && !origins.failed, originsLine],
            ] as const).map(([ok, label], i) => (
              <li key={i} className="flex flex-wrap items-center gap-3">
                <Badge tone={ok ? 'success' : 'neutral'}>{t(ok ? 'statusOk' : 'statusPending')}</Badge>
                <span className="min-w-0 text-fg-primary">{label}</span>
              </li>
            ))}
            {origins.failed ? <li className="text-fg-muted">{t('originsFailed')}</li> : null}
          </ul>
        </CardContent>
      </Card>

      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        {text('apiBaseUrl', true)}
        {text('deliveryBaseUrl', true)}
        {text('projectId', true)}
        {secret('apiKey', 'api_key')}
        {secret('playbackSecret', 'playback_secret')}
        {secret('webhookSecret', 'webhook_secret')}
        {text('profile', true)}
        <Field htmlFor="analysis" label={t('analysis')} help={t('analysisHelp')} error={errors.analysis?.message}>
          <Select id="analysis" value={watch('analysis')} onValueChange={(v) => setValue('analysis', v as Values['analysis'], { shouldDirty: true })}
            options={[{ value: 'default', label: t('analysisDefault') }, { value: 'on', label: t('analysisOn') }, { value: 'off', label: t('analysisOff') }]} />
        </Field>
        {text('analysisLanguage', true)}
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing} onClick={runTest}>{t('test')}</Button>
        </div>
        <p className="text-sm text-fg-muted">{t('testHelp')}</p>
        {result ? (
          <Alert tone={result.ok ? 'success' : 'danger'}>
            {result.ok ? t('testOk', { ms: result.elapsedMs, message: result.message }) : t('testFailed', { step: result.step, message: result.message })}
          </Alert>
        ) : null}
      </form>

      <Card>
        <CardHeader><CardTitle>{t('costTitle')}</CardTitle><CardDescription>{t('costBody')}</CardDescription></CardHeader>
        <CardContent><p className="text-sm text-fg-muted"><strong className="font-medium text-fg-primary">{t('privacyTitle')}. </strong>{t('privacyBody')}</p></CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('originsTitle')}</CardTitle><CardDescription>{t('originsBody')}</CardDescription></CardHeader>
        <CardContent className="grid gap-5">
          <CopyField label={t('originsLabel')} value={initial.desiredOrigins.join(', ')} copyLabel={t('copy')} copiedLabel={t('copied')} />
          <div className="flex flex-wrap items-center gap-4">
            <Button type="button" variant="secondary" loading={syncing} onClick={runSync}>{t('sync')}</Button>
          </div>
          {sync ? (
            <Alert tone={sync.overflow ? 'warning' : 'success'}>
              {t('syncOk', { count: sync.origins.length, max: sync.max, changed: t(sync.changed ? 'syncChanged' : 'syncUnchanged') })}
              {sync.overflow ? ` ${t('syncOverflow')}` : ''}
            </Alert>
          ) : null}
          {syncError ? <Alert tone="danger">{syncError}</Alert> : null}
        </CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('corsTitle')}</CardTitle><CardDescription>{t('corsBody')}</CardDescription></CardHeader>
        <CardContent><CopyField label={t('corsLabel')} value={initial.corsRuleJson} copyLabel={t('copy')} copiedLabel={t('copied')} /></CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('webhookTitle')}</CardTitle><CardDescription>{t('webhookBody')}</CardDescription></CardHeader>
        <CardContent><CopyField label={t('webhookLabel')} value={initial.webhookUrl} copyLabel={t('copy')} copiedLabel={t('copied')} /></CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('workerTitle')}</CardTitle><CardDescription>{t('workerBody')}</CardDescription></CardHeader>
        <CardContent>
          {initial.deliveryOrigin
            ? <CopyField label="VIDEO_SERVICE_ORIGINS" value={initial.deliveryOrigin} copyLabel={t('copy')} copiedLabel={t('copied')} />
            : <p className="text-sm text-fg-muted">{t('workerEmpty')}</p>}
        </CardContent>
      </Card>
    </div>
  );
}
