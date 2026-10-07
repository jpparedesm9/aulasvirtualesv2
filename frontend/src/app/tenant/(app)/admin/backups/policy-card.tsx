'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Card, CardContent, CardHeader, Checkbox, Field, Input, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import type { BackupPolicy } from '@/lib/api/types';

export function PolicyCard({ initial }: { initial: BackupPolicy }) {
  const t = useTranslations('backups');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const { toast } = useToast();
  const [saved, setSaved] = useState(initial);
  const [enabled, setEnabled] = useState(initial.enabled);
  const [interval, setIntervalHours] = useState(String(initial.intervalHours));
  const [keep, setKeep] = useState(String(initial.keepLast));
  const [files, setFiles] = useState(initial.includeFiles);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    const intervalHours = Number(interval);
    const keepLast = Number(keep);
    if (!Number.isInteger(intervalHours) || intervalHours < 1 || intervalHours > 720 || !Number.isInteger(keepLast) || keepLast < 1 || keepLast > 100) { setError(te('generic')); return; }
    setPending(true); setError(null);
    try {
      const policy = await api.put<BackupPolicy>('tenant/backups/policy', { enabled, intervalHours, keepLast, includeFiles: files });
      setSaved(policy);
      toast({ title: t('policySaved'), tone: 'success' });
    } catch { setError(te('generic')); } finally { setPending(false); }
  };

  return (
    <Card>
      <CardHeader><h2 className="text-base font-semibold tracking-tight text-fg-primary">{t('policyTitle')}</h2></CardHeader>
      <CardContent>
        <form onSubmit={submit} noValidate className="grid gap-7 sm:max-w-xl">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Checkbox id="po-enabled" checked={enabled} onCheckedChange={setEnabled} label={t('policyEnabled')} />
          <div className="grid gap-7 sm:grid-cols-2">
            <Field htmlFor="po-interval" label={t('interval')}><Input id="po-interval" type="number" min={1} max={720} value={interval} onChange={(e) => setIntervalHours(e.target.value)} disabled={!enabled} /></Field>
            <Field htmlFor="po-keep" label={t('keepLast')}><Input id="po-keep" type="number" min={1} max={100} value={keep} onChange={(e) => setKeep(e.target.value)} disabled={!enabled} /></Field>
          </div>
          <Checkbox id="po-files" checked={files} onCheckedChange={setFiles} label={t('policyFiles')} disabled={!enabled} />
          {saved.enabled && saved.nextRunAt ? <p className="text-sm text-fg-muted">{t('nextRun', { date: f.dateTime(new Date(saved.nextRunAt), { dateStyle: 'medium', timeStyle: 'short' }) })}</p> : null}
          <div><Button type="submit" loading={pending}>{tc('save')}</Button></div>
        </form>
      </CardContent>
    </Card>
  );
}
