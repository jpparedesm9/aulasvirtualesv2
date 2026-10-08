'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, CopyField, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import type { BunnySettings, BunnyTestResult, SettingView } from '@/lib/api/types';

const schema = z.object({
  libraryId: z.string().check(z.trim(), z.maxLength(12)),
  cdnHost: z.string().check(z.trim(), z.maxLength(253)),
  apiKey: z.string().check(z.trim(), z.maxLength(256)),
  tokenKey: z.string().check(z.trim(), z.maxLength(256)),
  readonlyKey: z.string().check(z.trim(), z.maxLength(256)),
});
type Values = z.output<typeof schema>;
type SecretName = 'apiKey' | 'tokenKey' | 'readonlyKey';

/** Los no secretos se envían siempre (en blanco = borrar); los secretos solo si se escribieron (en blanco = conservar). */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = { libraryId: v.libraryId, cdnHost: v.cdnHost };
  if (v.apiKey) body.apiKey = v.apiKey;
  if (v.tokenKey) body.tokenKey = v.tokenKey;
  if (v.readonlyKey) body.readonlyKey = v.readonlyKey;
  return body;
}

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);

/** Pantalla «Vídeo (Bunny Stream)» (spec §6): ajustes cifrados, prueba de conexión, URL del webhook y los dos pasos manuales. */
export function BunnyForm({ initial }: { initial: BunnySettings }) {
  const t = useTranslations('platformBunny');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<BunnyTestResult | null>(null);
  const [testing, setTesting] = useState(false);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: {
      libraryId: field(initial.fields, 'media.bunny.library_id')?.value ?? '', cdnHost: field(initial.fields, 'media.bunny.cdn_host')?.value ?? '',
      apiKey: '', tokenKey: '', readonlyKey: '',
    },
    mutate: (v) => api.put<BunnySettings>('platform/settings/bunny', toBody(v)),
    onSuccess: () => {
      form.resetField('apiKey'); form.resetField('tokenKey'); form.resetField('readonlyKey');
      toast({ title: t('saved'), tone: 'success' });
      setResult(null);
      router.refresh();
    },
  });
  const { register, formState: { errors } } = form;

  const runTest = async () => {
    setTesting(true);
    setResult(null);
    try {
      setResult(await api.post<BunnyTestResult>('platform/settings/bunny/test', toBody(form.getValues())));
    } catch (e) {
      toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally {
      setTesting(false);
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

  return (
    <div className="grid max-w-2xl gap-9">
      {!initial.configured ? <Alert tone="warning">{t('notConfigured')}</Alert> : null}

      <Card>
        <CardHeader><CardTitle id="bunny-status-title">{t('statusTitle')}</CardTitle></CardHeader>
        <CardContent>
          <ul aria-labelledby="bunny-status-title" className="grid gap-3 text-sm">
            <li><Badge tone={initial.configured ? 'success' : 'warning'}>{t(initial.configured ? 'statusConfigured' : 'statusNotConfigured')}</Badge></li>
            <li><Badge tone={initial.playbackReady ? 'success' : 'neutral'}>{t(initial.playbackReady ? 'statusPlayback' : 'statusNoPlayback')}</Badge></li>
            <li><Badge tone={initial.webhookReady ? 'success' : 'neutral'}>{t(initial.webhookReady ? 'statusWebhook' : 'statusNoWebhook')}</Badge></li>
          </ul>
        </CardContent>
      </Card>

      <form onSubmit={onSubmit} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="libraryId" label={t('libraryId')} help={t('libraryIdHelp')} error={errors.libraryId?.message}>
          <Input id="libraryId" inputMode="numeric" autoComplete="off" {...register('libraryId')} />
        </Field>
        {secret('apiKey', 'media.bunny.api_key')}
        {secret('tokenKey', 'media.bunny.token_key')}
        {secret('readonlyKey', 'media.bunny.readonly_key')}
        <Field htmlFor="cdnHost" label={t('cdnHost')} help={t('cdnHostHelp')} error={errors.cdnHost?.message}>
          <Input id="cdnHost" autoComplete="off" {...register('cdnHost')} />
        </Field>
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={testing} onClick={runTest}>{t('test')}</Button>
        </div>
        <p className="text-sm text-fg-muted">{t('testHelp')}</p>
        <div role="status">
          {result ? (
            <Alert tone={result.ok ? 'success' : 'danger'}>
              {result.ok ? t('testOk', { ms: result.elapsedMs, message: result.message }) : t('testFailed', { step: result.step, message: result.message })}
            </Alert>
          ) : null}
        </div>
      </form>

      <Card>
        <CardHeader><CardTitle id="bunny-guide-title">{t('guideTitle')}</CardTitle><CardDescription>{t('guideBody')}</CardDescription></CardHeader>
        <CardContent>
          <ul aria-label={t('guideList')} className="grid list-disc gap-3 pl-6 text-sm text-fg-primary">
            {(['guide1', 'guide2', 'guide3', 'guide4', 'guide5'] as const).map((k) => <li key={k}>{t(k)}</li>)}
          </ul>
        </CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('webhookTitle')}</CardTitle><CardDescription>{t('webhookBody')}</CardDescription></CardHeader>
        <CardContent><CopyField label={t('webhookLabel')} value={initial.webhookUrl} copyLabel={t('copy')} copiedLabel={t('copied')} /></CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle id="bunny-steps-title">{t('stepsTitle')}</CardTitle><CardDescription>{t('stepsBody')}</CardDescription></CardHeader>
        <CardContent>
          <ol aria-labelledby="bunny-steps-title" className="grid list-decimal gap-6 pl-6 text-sm text-fg-primary">
            <li className="grid gap-2">
              <span>{t('step1')}</span>
              <span><Badge tone={initial.playbackReady ? 'success' : 'neutral'}>{t(initial.playbackReady ? 'step1Ready' : 'step1Pending')}</Badge></span>
            </li>
            <li className="grid gap-2">
              <span>{t('step2')}</span>
              <span><Badge tone={initial.webhookReady ? 'success' : 'neutral'}>{t(initial.webhookReady ? 'step2Ready' : 'step2Pending')}</Badge></span>
            </li>
          </ol>
        </CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('workerTitle')}</CardTitle><CardDescription>{t('workerBody')}</CardDescription></CardHeader>
        <CardContent>
          {initial.cdnOrigin
            ? <CopyField label="MEDIA_CDN_ORIGINS" value={initial.cdnOrigin} copyLabel={t('copy')} copiedLabel={t('copied')} />
            : <p className="text-sm text-fg-muted">{t('workerEmpty')}</p>}
        </CardContent>
      </Card>

      <Card>
        <CardHeader><CardTitle>{t('checkTitle')}</CardTitle><CardDescription>{t('checkBody')}</CardDescription></CardHeader>
      </Card>
    </div>
  );
}
