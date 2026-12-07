'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, CopyField, Field, Input, Select, useToast } from '@/components/ui';
import { CollapsibleSection } from '@/components/ui/collapsible-section';
import { api } from '@/lib/api/client';
import type { MeetingProvider, NexoraSettings, NexoraTestResult } from '@/lib/api/types';

const PATH = 'platform/settings/nexora';
const PROVIDERS: MeetingProvider[] = ['REALTIMEKIT', 'NEXORA'];
/** Failure codes with a text of their own (`platformNexora.errors`); any other code is shown as «Nexora answered with the code …». */
const KNOWN_ERRORS = ['not-configured', 'INVALID_KEY', 'KEY_SERVICE_MISMATCH', 'TENANT_SUSPENDED', 'SERVICE_DISABLED', 'BUDGET_EXCEEDED', 'RATE_LIMITED', 'timeout', 'unreachable'];

type Outcome = { kind: 'test' | 'connect'; result: NexoraTestResult };

/**
 * Function: NexoraForm
 *
 * Platform page «Reuniones (Nexora)» (spec 2026-12-06 §4.6 and §4.7): the API key (never rendered back), the default meeting provider of
 * the platform, «Probar conexión» (nothing is stored), «Conectar» (registers the webhook with the SAVED key) and, under «Avanzado», the
 * optional base URL. A failure shows the named blocker of Nexora in plain words.
 *
 * Parameters:
 *
 *    initial - Settings loaded by the server page.
 */
export function NexoraForm({ initial }: { initial: NexoraSettings }) {
  const t = useTranslations('platformNexora');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [settings, setSettings] = useState(initial);
  const [apiKey, setApiKey] = useState('');
  const [baseUrl, setBaseUrl] = useState(initial.baseUrl);
  const [provider, setProvider] = useState<MeetingProvider>(initial.provider);
  const [formError, setFormError] = useState<string | null>(null);
  const [outcome, setOutcome] = useState<Outcome | null>(null);
  const [pending, setPending] = useState<'save' | 'test' | 'connect' | null>(null);

  const messageOf = (e: unknown) => (e instanceof Error && e.message ? e.message : te('network'));
  // A result stops being true as soon as anything in the form changes.
  const edit = <T,>(set: (v: T) => void) => (v: T) => { set(v); setOutcome(null); };

  const save = async (e: FormEvent) => {
    e.preventDefault();
    setPending('save');
    setFormError(null);
    setOutcome(null);
    try {
      // A blank key keeps the saved one (it is left out); a blank base URL clears it; the provider always travels.
      const key = apiKey.trim();
      setSettings(await api.put<NexoraSettings>(PATH, { ...(key ? { apiKey: key } : {}), baseUrl: baseUrl.trim(), provider }));
      setApiKey('');
      toast({ title: t('saved'), tone: 'success' });
      router.refresh();
    } catch (err) {
      setFormError(messageOf(err));
    } finally {
      setPending(null);
    }
  };

  /** «Probar conexión» proposes what is typed (key, base URL) over what is saved; nothing is stored. */
  const runTest = async () => {
    setPending('test');
    setFormError(null);
    setOutcome(null);
    try {
      const key = apiKey.trim();
      const url = baseUrl.trim();
      setOutcome({ kind: 'test', result: await api.post<NexoraTestResult>(`${PATH}/test`, { ...(key ? { apiKey: key } : {}), ...(url ? { baseUrl: url } : {}) }) });
    } catch (err) {
      setFormError(messageOf(err));
    } finally {
      setPending(null);
    }
  };

  const connect = async () => {
    setPending('connect');
    setFormError(null);
    setOutcome(null);
    try {
      const result = await api.post<NexoraTestResult>(`${PATH}/connect`);
      setOutcome({ kind: 'connect', result });
      if (result.ok) {
        setSettings((s) => ({ ...s, connected: true }));
        router.refresh();
      }
    } catch (err) {
      setFormError(messageOf(err));
    } finally {
      setPending(null);
    }
  };

  const errorText = (code: string | null) => (code && KNOWN_ERRORS.includes(code) ? t(`errors.${code}` as 'errors.timeout') : t('errors.unknown', { code: code ?? '' }));
  const status = [
    [settings.apiKeySet, t(settings.apiKeySet ? 'statusKeySet' : 'statusKeyMissing')],
    [settings.connected, t(settings.connected ? 'statusConnected' : 'statusNotConnected')],
  ] as const;
  const busy = pending !== null;

  return (
    <div className="grid max-w-2xl gap-9">
      <Card>
        <CardHeader><CardTitle id="nexora-status-title">{t('statusTitle')}</CardTitle></CardHeader>
        <CardContent>
          <ul aria-labelledby="nexora-status-title" className="grid gap-3 text-sm">
            {status.map(([ok, label]) => (
              <li key={label} className="flex flex-wrap items-center gap-3">
                <Badge tone={ok ? 'success' : 'neutral'} dot aria-hidden />
                <span className="min-w-0 text-fg-primary">{label}</span>
              </li>
            ))}
          </ul>
        </CardContent>
      </Card>

      <form onSubmit={save} noValidate className="grid gap-7">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <Field htmlFor="nexoraApiKey" label={t('apiKey')} help={t(settings.apiKeySet ? 'apiKeyKeep' : 'apiKeyHelp')}>
          <Input id="nexoraApiKey" type="password" autoComplete="new-password" maxLength={300} placeholder={settings.apiKeySet ? '••••••••' : ''}
            value={apiKey} onChange={(e) => edit(setApiKey)(e.target.value)} />
        </Field>
        <Field htmlFor="nexoraProvider" label={t('provider')} help={t('providerHelp')}>
          <Select id="nexoraProvider" value={provider} onValueChange={(v) => edit(setProvider)(v as MeetingProvider)}
            options={PROVIDERS.map((p) => ({ value: p, label: t(`provider${p}`) }))} />
        </Field>
        <p className="-mt-3 text-sm text-fg-muted">{t('recordingNote')}</p>
        {provider === 'NEXORA' && !settings.connected ? <Alert tone="warning">{t('providerNotConnected')}</Alert> : null}
        <CollapsibleSection title={t('advanced')} defaultOpen={false}>
          <Field htmlFor="nexoraBaseUrl" label={t('baseUrl')} help={t('baseUrlHelp')}>
            <Input id="nexoraBaseUrl" type="url" autoComplete="off" maxLength={300} value={baseUrl} onChange={(e) => edit(setBaseUrl)(e.target.value)} />
          </Field>
        </CollapsibleSection>
        <div className="flex flex-wrap items-center gap-4">
          <Button type="submit" loading={pending === 'save'} disabled={busy && pending !== 'save'}>{t('save')}</Button>
          <Button type="button" variant="secondary" loading={pending === 'test'} disabled={busy && pending !== 'test'} onClick={runTest}>{t('test')}</Button>
          <Button type="button" variant="secondary" loading={pending === 'connect'} disabled={!settings.apiKeySet || (busy && pending !== 'connect')} onClick={connect}>{t('connect')}</Button>
        </div>
        <p className="text-sm text-fg-muted">{t('actionsHelp')}</p>
        <div data-testid="nexora-result" aria-live="polite">
          {outcome ? (
            <Alert tone={outcome.result.ok ? 'success' : 'danger'}>
              {outcome.result.ok ? t(outcome.kind === 'test' ? 'testOk' : 'connectOk') : t('failed')}
              {outcome.result.ok ? null : <span className="mt-1 block">{errorText(outcome.result.error)}</span>}
            </Alert>
          ) : null}
        </div>
      </form>

      <Card>
        <CardHeader><CardTitle>{t('webhookTitle')}</CardTitle><CardDescription>{t('webhookBody')}</CardDescription></CardHeader>
        <CardContent>
          {settings.connected
            ? <CopyField label={t('webhookLabel')} value={settings.webhookUrl} copyLabel={t('copy')} copiedLabel={t('copied')} />
            : <p className="text-sm text-fg-muted">{t('webhookPending')}</p>}
        </CardContent>
      </Card>
    </div>
  );
}
