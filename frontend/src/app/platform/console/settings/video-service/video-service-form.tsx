'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import * as z from 'zod/mini';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, CopyField, Field, Input, Select, useToast } from '@/components/ui';
import { CollapsibleSection } from '@/components/ui/collapsible-section';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { OriginsSyncResult, SettingView, VideoServiceSettings, VideoServiceTestResult } from '@/lib/api/types';

const DEFAULT_API_BASE_URL = 'https://video-api.kiwikoders.com';

const schema = z.object({
  apiKey: z.string().check(z.trim(), z.maxLength(300)),
  apiBaseUrl: z.string().check(z.trim(), z.maxLength(512)),
  profile: z.string().check(z.trim(), z.maxLength(100)),
  analysis: z.enum(['default', 'on', 'off']),
  analysisLanguage: z.string().check(z.trim(), z.maxLength(16)),
});
type Values = z.output<typeof schema>;

/** La URL del gateway y la clave solo viajan si tienen valor (en blanco = conservar); el resto siempre (en blanco = borrar). `analysis` por defecto = en blanco (el servicio lo toma como activado). El proyecto, la entrega y los secretos los entrega el servicio al conectar. */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = { profile: v.profile, analysis: v.analysis === 'default' ? '' : v.analysis, analysisLanguage: v.analysisLanguage };
  if (v.apiBaseUrl) body.apiBaseUrl = v.apiBaseUrl;
  if (v.apiKey) body.apiKey = v.apiKey;
  return body;
}

const FIELD_OF_KEY: Record<string, keyof Values> = {
  api_base_url: 'apiBaseUrl', api_key: 'apiKey', profile: 'profile', analysis: 'analysis', analysis_language: 'analysisLanguage',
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

/** Pantalla «Servicio de vídeo»: se conecta con la clave API; prueba de conexión, orígenes permitidos, CORS y webhook. */
export function VideoServiceForm({ initial }: { initial: VideoServiceSettings }) {
  const t = useTranslations('platformVideoService');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const format = useFormatter();
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<VideoServiceTestResult | null>(null);
  const [testing, setTesting] = useState(false);
  const [sync, setSync] = useState<OriginsSyncResult | null>(null);
  const [syncError, setSyncError] = useState<string | null>(null);
  const [syncing, setSyncing] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const [disconnectError, setDisconnectError] = useState<string | null>(null);

  const initialAnalysis = field(initial.fields, 'analysis')?.value;
  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      apiBaseUrl: field(initial.fields, 'api_base_url')?.value ?? DEFAULT_API_BASE_URL, apiKey: '',
      profile: field(initial.fields, 'profile')?.value ?? '', analysis: initialAnalysis === 'on' || initialAnalysis === 'off' ? initialAnalysis : 'default',
      analysisLanguage: field(initial.fields, 'analysis_language')?.value ?? '',
    },
    mutate: (v) => api.put<VideoServiceSettings>('platform/settings/video-service', toBody(v)),
    onSuccess: () => {
      form.resetField('apiKey');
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

  const apiKey = field(initial.fields, 'api_key');
  const text = (name: 'apiBaseUrl' | 'profile' | 'analysisLanguage') => (
    <Field htmlFor={name} label={t(name)} help={t(`${name}Help`)} error={errors[name]?.message}>
      <Input id={name} autoComplete="off" {...register(name)} />
    </Field>
  );
  const disconnect = async () => {
    setDisconnectError(null);
    await api.delete<VideoServiceSettings>('platform/settings/video-service/connection');
    setConfirming(false);
    toast({ title: t('disconnected'), tone: 'success' });
    setResult(null);
    router.refresh();
  };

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
              [Boolean(initial.projectId), initial.projectId ? t('statusProject', { id: initial.projectId }) : t('statusNoProject')],
              [initial.playbackReady, initial.playbackReady ? t('statusDelivery', { url: initial.deliveryBaseUrl }) : t('statusNoDelivery')],
              [initial.webhookRegistered, t(initial.webhookRegistered ? 'statusWebhookRegistered' : 'statusWebhookUnregistered')],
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
        <Field htmlFor="apiKey" label={t('apiKey')} help={apiKey?.set ? t('secretKeep') : t('apiKeyHelp')} error={errors.apiKey?.message}>
          <Input id="apiKey" type="password" autoComplete="new-password" placeholder={apiKey?.set ? `••••${apiKey.last4 ?? ''}` : ''} {...register('apiKey')} />
        </Field>
        <CollapsibleSection title={t('advanced')} defaultOpen={false}>
          <div className="grid gap-7">
            {text('apiBaseUrl')}
            {text('profile')}
            <Field htmlFor="analysis" label={t('analysis')} help={t('analysisHelp')} error={errors.analysis?.message}>
              <Select id="analysis" value={watch('analysis')} onValueChange={(v) => setValue('analysis', v as Values['analysis'], { shouldDirty: true })}
                options={[{ value: 'default', label: t('analysisDefault') }, { value: 'on', label: t('analysisOn') }, { value: 'off', label: t('analysisOff') }]} />
            </Field>
            {text('analysisLanguage')}
          </div>
        </CollapsibleSection>
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t(initial.configured ? 'save' : 'connect')}</Button>
          <Button type="button" variant="secondary" loading={testing} onClick={runTest}>{t('test')}</Button>
          {initial.configured ? <Button type="button" variant="secondary" onClick={() => setConfirming(true)}>{t('disconnect')}</Button> : null}
        </div>
        {disconnectError ? <Alert tone="danger">{disconnectError}</Alert> : null}
        <p className="text-sm text-fg-muted">{t('testHelp')}</p>
        {result ? (
          <Alert tone={result.ok ? 'success' : 'danger'}>
            {result.ok ? t('testOk', { ms: result.elapsedMs, message: result.message }) : t('testFailed', { step: result.step, message: result.message })}
          </Alert>
        ) : null}
      </form>

      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        <AlertDialogContent title={t('disconnectTitle')} description={t('disconnectBody')} confirmLabel={t('disconnectConfirm')} cancelLabel={tc('cancel')}
          tone="danger" onConfirm={disconnect}
          onError={(e: unknown) => { setConfirming(false); setDisconnectError(e instanceof Error && e.message ? e.message : te('network')); }} />
      </AlertDialog>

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
