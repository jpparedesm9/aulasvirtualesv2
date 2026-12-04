'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, Switch, useToast } from '@/components/ui';
import { AppLink } from '@/components/ui/app-link';
import { api } from '@/lib/api/client';
import type { DocumentsSettings } from '@/lib/api/types';

const PATH = 'platform/settings/video-service/documents';

/**
 * Function: DocumentsSection
 *
 * "Documents" section of the video service screen: its own key, the OCR switch (saved on its own as it changes), the state of the
 * connection and disconnecting. A saved key is never rendered.
 *
 * Parameters:
 *
 *    initial - Connection state loaded by the server page.
 */
export function DocumentsSection({ initial }: { initial: DocumentsSettings }) {
  const t = useTranslations('platformDocuments');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [settings, setSettings] = useState(initial);
  const [apiKey, setApiKey] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [confirming, setConfirming] = useState(false);

  const messageOf = (e: unknown) => (e instanceof Error && e.message ? e.message : te('network'));

  const save = async (body: { apiKey?: string; ocr?: 'on' | 'off' }) => {
    setError(null);
    setPending(true);
    try {
      setSettings(await api.put<DocumentsSettings>(PATH, body));
      if (body.apiKey) setApiKey('');
      toast({ title: t('saved'), tone: 'success' });
      router.refresh();
    } catch (e) {
      setError(messageOf(e));
    } finally {
      setPending(false);
    }
  };

  const submit = (e: FormEvent) => {
    e.preventDefault();
    const key = apiKey.trim();
    if (key) void save({ apiKey: key });
  };

  const disconnect = async () => {
    setError(null);
    setSettings(await api.delete<DocumentsSettings>(`${PATH}/connection`));
    setConfirming(false);
    toast({ title: t('disconnected'), tone: 'success' });
    router.refresh();
  };

  const status = [
    [settings.configured, t(settings.configured ? 'statusConnected' : 'statusNotConnected')],
    ...(settings.configured
      ? [
          [true, t('statusProject', { id: settings.projectId })],
          [settings.webhookRegistered, t(settings.webhookRegistered ? 'statusWebhookRegistered' : 'statusWebhookUnregistered')],
        ]
      : []),
  ] as [boolean, string][];

  return (
    <Card>
      <CardHeader>
        <CardTitle>{t('sectionTitle')}</CardTitle>
        <CardDescription>{t('sectionDescription')}</CardDescription>
      </CardHeader>
      <CardContent className="grid gap-7">
        <ul className="grid gap-3 text-sm">
          {status.map(([ok, label]) => (
            <li key={label} className="flex flex-wrap items-center gap-3">
              <Badge tone={ok ? 'success' : 'neutral'} dot aria-hidden />
              <span className="min-w-0 text-fg-primary">{label}</span>
            </li>
          ))}
        </ul>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="documentsApiKey" label={t('apiKey')} help={t(settings.apiKeySet ? 'apiKeyKeep' : 'apiKeyHelp')}>
            <Input id="documentsApiKey" type="password" autoComplete="new-password" maxLength={300} value={apiKey} onChange={(e) => setApiKey(e.target.value)} />
          </Field>
          <div className="grid gap-2">
            <Switch id="documentsOcr" label={t('ocr')} checked={settings.ocr} disabled={pending} aria-describedby="documentsOcrHelp"
              onCheckedChange={(on) => void save({ ocr: on ? 'on' : 'off' })} />
            <p id="documentsOcrHelp" className="text-sm text-fg-muted">{t('ocrHelp')}</p>
          </div>
          <div className="flex flex-wrap items-center gap-4">
            <Button type="submit" loading={pending} disabled={!apiKey.trim()}>{t(settings.configured ? 'save' : 'connect')}</Button>
            {settings.configured ? <Button type="button" variant="secondary" onClick={() => setConfirming(true)}>{t('disconnect')}</Button> : null}
            {settings.configured ? <AppLink href="/console/settings/ocr-test">{t('goToTests')}</AppLink> : null}
          </div>
        </form>
      </CardContent>
      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        <AlertDialogContent title={t('disconnectTitle')} description={t('disconnectBody')} confirmLabel={t('disconnectConfirm')} cancelLabel={tc('cancel')}
          tone="danger" onConfirm={disconnect} onError={(e: unknown) => { setConfirming(false); setError(messageOf(e)); }} />
      </AlertDialog>
    </Card>
  );
}
