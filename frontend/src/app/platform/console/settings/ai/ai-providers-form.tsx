'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import * as z from 'zod/mini';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, useToast } from '@/components/ui';
import { useApiForm } from '@/components/forms/use-api-form';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { AiProvider, AiSettings, AiTestResult, SettingView } from '@/lib/api/types';
import { PROVIDER_KEY } from '../../ai/provider-key';

const str = (max: number) => z.string().check(z.trim(), z.maxLength(max));
const schema = z.object({
  bedrockRegion: str(32), bedrockAccessKey: str(128), bedrockSecretKey: str(128),
  deepInfraApiKey: str(256), deepInfraBaseUrl: str(512), anthropicApiKey: str(256), anthropicBaseUrl: str(512),
  queueMaxWaitMs: str(10), queueFallbackWaitMs: str(10), cacheChatTtlHours: str(10), cacheEmbeddingTtlDays: str(10),
  providerTimeoutMs: str(10), retryFastFailMs: str(10),
});
type Values = z.output<typeof schema>;
type Name = keyof Values;
const SECRETS: Name[] = ['bedrockAccessKey', 'bedrockSecretKey', 'deepInfraApiKey', 'anthropicApiKey'];
const PLAIN: Name[] = ['bedrockRegion', 'deepInfraBaseUrl', 'anthropicBaseUrl', 'queueMaxWaitMs', 'queueFallbackWaitMs', 'cacheChatTtlHours', 'cacheEmbeddingTtlDays', 'providerTimeoutMs', 'retryFastFailMs'];
const KEY_OF: Record<Name, string> = {
  bedrockRegion: 'ai.bedrock.region', bedrockAccessKey: 'ai.bedrock.access_key', bedrockSecretKey: 'ai.bedrock.secret_key',
  deepInfraApiKey: 'ai.deepinfra.api_key', deepInfraBaseUrl: 'ai.deepinfra.base_url',
  anthropicApiKey: 'ai.anthropic.api_key', anthropicBaseUrl: 'ai.anthropic.base_url',
  queueMaxWaitMs: 'ai.queue.max_wait_ms', queueFallbackWaitMs: 'ai.queue.fallback_wait_ms', cacheChatTtlHours: 'ai.cache.chat_ttl_hours',
  cacheEmbeddingTtlDays: 'ai.cache.embedding_ttl_days', providerTimeoutMs: 'ai.provider.timeout_ms', retryFastFailMs: 'ai.retry.fast_fail_ms',
};
const DEFAULTS: Partial<Record<Name, string>> = {
  deepInfraBaseUrl: 'https://api.deepinfra.com/v1/openai', anthropicBaseUrl: 'https://api.anthropic.com', queueMaxWaitMs: '30000', queueFallbackWaitMs: '5000', cacheChatTtlHours: '24',
  cacheEmbeddingTtlDays: '90', providerTimeoutMs: '60000', retryFastFailMs: '10000',
};
const NAME_OF_KEY = Object.fromEntries(Object.entries(KEY_OF).map(([n, k]) => [k, n])) as Record<string, Name>;

/** Los no secretos se envían siempre (en blanco = borrar); los secretos solo si se escribieron (en blanco = conservar). */
function toBody(v: Values): Record<string, string> {
  const body: Record<string, string> = {};
  for (const n of PLAIN) body[n] = v[n];
  for (const n of SECRETS) if (v[n]) body[n] = v[n];
  return body;
}

/** El 422 llega como «ai.bedrock.region: motivo» (o «anthropicBaseUrl: motivo» en el paso de configuración): se reparte por campo sin mostrar la clave interna. */
function fieldErrorsOf(e: unknown): Partial<Record<Name, string>> {
  const out: Partial<Record<Name, string>> = {};
  if (!isApiError(e)) return out;
  for (const m of e.message.matchAll(/(ai\.[a-z_.]+|[a-zA-Z]+): ([^;]+)/g)) {
    const name = NAME_OF_KEY[m[1]!] ?? (m[1]! in KEY_OF ? (m[1] as Name) : undefined);
    if (name) out[name] = m[2]!.trim();
  }
  return out;
}

const field = (fields: SettingView[], key: string) => fields.find((f) => f.key === key);

export function AiProvidersForm({ initial }: { initial: AiSettings }) {
  const t = useTranslations('platformAi');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [result, setResult] = useState<{ provider: AiProvider; r: AiTestResult } | null>(null);
  const [testing, setTesting] = useState<AiProvider | null>(null);

  const { form, onSubmit, formError, pending } = useApiForm({
    schema, fallbackError: te('network'),
    defaultValues: Object.fromEntries((Object.keys(KEY_OF) as Name[]).map((n) => [n, SECRETS.includes(n) ? '' : (field(initial.fields, KEY_OF[n])?.value ?? '')])) as Values,
    mutate: (v) => api.put<AiSettings>('platform/settings/ai', toBody(v)),
    onSuccess: () => { for (const n of SECRETS) form.resetField(n); toast({ title: t('saved'), tone: 'success' }); setResult(null); router.refresh(); },
  });
  const { register, formState: { errors } } = form;
  useEffect(() => { const sub = form.watch(() => setResult(null)); return () => sub.unsubscribe(); }, [form]);

  const runTest = async (provider: AiProvider) => {
    setTesting(provider); setResult(null);
    try {
      setResult({ provider, r: await api.post<AiTestResult>(`platform/settings/ai/test/${provider}`, toBody(form.getValues())) });
    } catch (e) {
      const byField = Object.entries(fieldErrorsOf(e));
      if (byField.length > 0) for (const [name, message] of byField) form.setError(name as Name, { message });
      else toast({ title: e instanceof Error ? e.message : te('network'), tone: 'danger' });
    } finally { setTesting(null); }
  };

  const input = (name: Name, label: string, help?: string) => {
    const f = field(initial.fields, KEY_OF[name]);
    const secret = SECRETS.includes(name);
    return (
      <Field htmlFor={name} label={label} help={secret ? (f?.set ? t('secretKeep') : t('secretMissing')) : help} error={errors[name]?.message}>
        <Input id={name} type={secret ? 'password' : 'text'} autoComplete={secret ? 'new-password' : 'off'} inputMode={name.endsWith('Ms') || name.includes('Ttl') ? 'numeric' : undefined}
          placeholder={secret ? (f?.set ? `••••${f.last4 ?? ''}` : '') : DEFAULTS[name]} {...register(name)} />
      </Field>
    );
  };
  const providerName = (p: AiProvider) => t(PROVIDER_KEY[p]);
  const status = (ok: boolean) => <Badge tone={ok ? 'success' : 'neutral'}>{t(ok ? 'configured' : 'notConfigured')}</Badge>;

  return (
    <form onSubmit={onSubmit} noValidate className="grid max-w-2xl gap-9">
      {formError ? <Alert tone="danger">{formError}</Alert> : null}
      <Card>
        <CardHeader><CardTitle>{t('bedrock')}</CardTitle><CardDescription>{t('bedrockHelp')}</CardDescription></CardHeader>
        <CardContent className="grid gap-7">
          <div>{status(initial.bedrockConfigured)}</div>
          {input('bedrockRegion', t('bedrockRegion'), t('bedrockRegionHelp'))}
          {input('bedrockAccessKey', t('bedrockAccessKey'))}
          {input('bedrockSecretKey', t('bedrockSecretKey'))}
          <div><Button type="button" variant="secondary" loading={testing === 'BEDROCK'} onClick={() => runTest('BEDROCK')}>{t('test', { provider: t('bedrock') })}</Button></div>
        </CardContent>
      </Card>
      <Card>
        <CardHeader><CardTitle>{t('deepinfra')}</CardTitle></CardHeader>
        <CardContent className="grid gap-7">
          <div>{status(initial.deepInfraConfigured)}</div>
          {input('deepInfraApiKey', t('deepInfraApiKey'))}
          {input('deepInfraBaseUrl', t('deepInfraBaseUrl'), `${t('deepInfraBaseUrlHelp')} ${t('testUrlNeedsKey')}`)}
          <div><Button type="button" variant="secondary" loading={testing === 'DEEPINFRA'} onClick={() => runTest('DEEPINFRA')}>{t('test', { provider: t('deepinfra') })}</Button></div>
        </CardContent>
      </Card>
      <Card>
        <CardHeader><CardTitle>{t('anthropic')}</CardTitle><CardDescription>{t('anthropicHelp')}</CardDescription></CardHeader>
        <CardContent className="grid gap-7">
          <div>{status(initial.anthropicConfigured)}</div>
          {input('anthropicApiKey', t('anthropicApiKey'))}
          {input('anthropicBaseUrl', t('anthropicBaseUrl'), `${t('anthropicBaseUrlHelp')} ${t('testUrlNeedsKey')}`)}
          <div><Button type="button" variant="secondary" loading={testing === 'ANTHROPIC'} onClick={() => runTest('ANTHROPIC')}>{t('test', { provider: t('anthropic') })}</Button></div>
        </CardContent>
      </Card>
      {result ? (
        <Alert tone={result.r.ok ? 'success' : 'danger'}>
          {result.r.ok ? t('testOk', { provider: providerName(result.provider), message: result.r.message, ms: result.r.elapsedMs })
            : t('testFailed', { provider: providerName(result.provider), step: result.r.step, message: result.r.message })}
        </Alert>
      ) : null}
      <p className="text-sm text-fg-muted">{t('testHelp')}</p>
      <Card>
        <CardHeader><CardTitle>{t('paramsTitle')}</CardTitle><CardDescription>{t('paramsBody')}</CardDescription></CardHeader>
        <CardContent className="grid gap-7 sm:grid-cols-2">
          {input('queueMaxWaitMs', t('queueMaxWaitMs'))}
          {input('queueFallbackWaitMs', t('queueFallbackWaitMs'))}
          {input('cacheChatTtlHours', t('cacheChatTtlHours'))}
          {input('cacheEmbeddingTtlDays', t('cacheEmbeddingTtlDays'))}
          {input('providerTimeoutMs', t('providerTimeoutMs'))}
          {input('retryFastFailMs', t('retryFastFailMs'))}
        </CardContent>
      </Card>
      <div><Button type="submit" loading={pending}>{t('save')}</Button></div>
    </form>
  );
}
