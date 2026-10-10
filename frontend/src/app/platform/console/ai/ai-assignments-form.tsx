'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState } from 'react';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, Select, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { AiAssignment, AiAssignmentUpdate, AiModel, AiModelTestResult, AiSettings, AiSlot } from '@/lib/api/types';

const NONE = '__none__';

function SectionCard({ a, models, settings }: { a: AiAssignment; models: AiModel[]; settings: AiSettings }) {
  const t = useTranslations('platformAi');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const kind = a.slot === 'EMBEDDING' ? 'EMBEDDING' : 'CHAT';
  const options = models.filter((m) => m.active && m.kind === kind).map((m) => ({ value: m.id, label: `${m.label} · ${t(m.provider === 'BEDROCK' ? 'bedrock' : 'deepinfra')}` }));
  const [primary, setPrimary] = useState(a.primary?.id ?? NONE);
  const [fallback, setFallback] = useState(a.fallback?.id ?? NONE);
  const [temperature, setTemperature] = useState(String(a.temperature));
  const [maxTokens, setMaxTokens] = useState(a.maxTokens?.toString() ?? '');
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [testing, setTesting] = useState(false);
  const [results, setResults] = useState<{ label: string; r: AiModelTestResult }[]>([]);
  const configured = (m: AiModel | null) => !m || (m.provider === 'BEDROCK' ? settings.bedrockConfigured : settings.deepInfraConfigured);
  const titleId = `ai-slot-${a.slot}`;

  const save = async () => {
    setPending(true); setError(null);
    const temp = Number(temperature);
    if (!Number.isFinite(temp) || temp < 0 || temp > 2) { setError(t('temperature') + ': 0–2'); setPending(false); return; }
    if (primary !== NONE && primary === fallback) { setError(`${t('fallback')}: ${t('fallbackSameAsPrimary')}`); setPending(false); return; }
    const body: AiAssignmentUpdate = { primaryModelId: primary === NONE ? null : primary, fallbackModelId: a.slot === 'EMBEDDING' || fallback === NONE ? null : fallback, temperature: temp, maxTokens: maxTokens ? Number(maxTokens) : null };
    try { await api.put(`platform/ai/assignments/${a.slot}`, body); toast({ title: t('assignmentSaved'), tone: 'success' }); router.refresh(); }
    catch (e) { setError(isApiError(e) && e.message ? e.message : te('generic')); } finally { setPending(false); }
  };
  const changePrimary = (v: string) => { setPrimary(v); if (v !== NONE && v === fallback) setFallback(NONE); };
  const test = async () => {
    setTesting(true); setResults([]);
    const targets = [a.primary, a.fallback].filter((m): m is AiModel => m != null);
    const out = await Promise.allSettled(targets.map((m) => api.post<AiModelTestResult>(`platform/ai/models/${m.id}/test`)));
    setResults(out.map((o, i) => ({
      label: targets[i]!.label,
      r: o.status === 'fulfilled' ? o.value
        : { ok: false, message: o.reason instanceof Error && o.reason.message ? o.reason.message : te('generic'), elapsedMs: 0, promptTokens: 0, completionTokens: 0, jsonHonored: null },
    })));
    router.refresh(); setTesting(false);
  };
  const status = !a.primary ? ['neutral', 'statusNoModel'] as const : !a.ready ? ['warning', 'statusNoCredentials'] as const
    : a.primary.lastTestOk === false ? ['danger', 'statusTestFailed'] as const
      : a.primary.lastTestOk == null ? ['warning', 'statusUntested'] as const : ['success', 'statusReady'] as const;

  return (
    <section aria-labelledby={titleId}>
      <Card>
        <CardHeader>
          <CardTitle id={titleId}>{t(`slot${a.slot}`)}</CardTitle>
          <CardDescription>{t(`slotHelp${a.slot}`)}</CardDescription>
        </CardHeader>
        <CardContent className="grid gap-6">
          <div className="flex flex-wrap items-center gap-3"><Badge tone={status[0]}>{t(status[1])}</Badge>
            {a.fallback && !configured(a.fallback) ? <span className="text-sm text-fg-muted">{t('fallback')}: {t('statusNoCredentials')}</span> : null}</div>
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {options.length === 0 ? <Alert tone="warning">{t('noActiveModels')}</Alert> : null}
          <Field htmlFor={`${a.slot}-primary`} label={t('primary')}>
            <Select id={`${a.slot}-primary`} value={primary} onValueChange={changePrimary} options={[{ value: NONE, label: t('statusNoModel') }, ...options]} />
          </Field>
          {a.slot === 'EMBEDDING' ? <p className="text-sm text-fg-muted">{t('slotNoFallbackEMBEDDING')}</p> : (
            <Field htmlFor={`${a.slot}-fallback`} label={t('fallback')} help={t('fallbackHelp')}>
              <Select id={`${a.slot}-fallback`} value={fallback} onValueChange={setFallback} options={[{ value: NONE, label: t('noFallback') }, ...options.filter((o) => o.value !== primary)]} />
            </Field>
          )}
          {kind === 'CHAT' ? (
            <div className="grid gap-6 sm:grid-cols-2">
              <Field htmlFor={`${a.slot}-temperature`} label={t('temperature')}><Input id={`${a.slot}-temperature`} inputMode="decimal" value={temperature} onChange={(e) => setTemperature(e.target.value)} /></Field>
              <Field htmlFor={`${a.slot}-maxTokens`} label={t('maxTokens')} help={t('maxTokensHelp')}><Input id={`${a.slot}-maxTokens`} inputMode="numeric" value={maxTokens} onChange={(e) => setMaxTokens(e.target.value)} /></Field>
            </div>
          ) : null}
          <div className="flex flex-wrap gap-4">
            <Button type="button" loading={pending} onClick={save}>{t('save')}</Button>
            <Button type="button" variant="secondary" loading={testing} disabled={!a.primary} onClick={test}>{t('testSection')}</Button>
          </div>
          {results.map((x) => <Alert key={x.label} tone={x.r.ok ? 'success' : 'danger'}>{t(x.r.ok ? 'modelTestOk' : 'modelTestFailed', { label: x.label, message: x.r.message })}</Alert>)}
        </CardContent>
      </Card>
    </section>
  );
}

export function AiAssignmentsForm({ assignments, models, settings }: { assignments: AiAssignment[]; models: AiModel[]; settings: AiSettings }) {
  const order: AiSlot[] = ['TEACHER', 'STUDENT', 'EMBEDDING'];
  return (
    <div className="grid gap-7 lg:grid-cols-3">
      {order.map((slot) => { const a = assignments.find((x) => x.slot === slot); return a ? <SectionCard key={slot} a={a} models={models} settings={settings} /> : null; })}
    </div>
  );
}
