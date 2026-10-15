'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import { PROVIDER_KEY } from './provider-key';
import { Alert, Badge, Button, Card, CardContent, CardDescription, CardHeader, CardTitle, Field, Input, Select, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { AiAssignment, AiAssignmentUpdate, AiModel, AiModelTestResult, AiSettings, AiSlot } from '@/lib/api/types';

const NONE = '__none__';
const MAX_FALLBACKS = 4;

function SectionCard({ a, models, settings }: { a: AiAssignment; models: AiModel[]; settings: AiSettings }) {
  const t = useTranslations('platformAi');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const kind = a.slot === 'EMBEDDING' ? 'EMBEDDING' : 'CHAT';
  const options = models.filter((m) => m.active && m.kind === kind).map((m) => ({ value: m.id, label: `${m.label} · ${t(PROVIDER_KEY[m.provider])}` }));
  const [primary, setPrimary] = useState(a.primary?.id ?? NONE);
  const [chain, setChain] = useState<string[]>(a.fallbacks.map((m) => m.id));
  const [temperature, setTemperature] = useState(String(a.temperature));
  const [maxTokens, setMaxTokens] = useState(a.maxTokens?.toString() ?? '');
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [testing, setTesting] = useState(false);
  const [results, setResults] = useState<{ label: string; r: AiModelTestResult }[]>([]);
  const configured = (m: AiModel) => (m.provider === 'BEDROCK' ? settings.bedrockConfigured : m.provider === 'ANTHROPIC' ? settings.anthropicConfigured : settings.deepInfraConfigured);
  const byId = new Map(models.map((m) => [m.id, m]));
  const chainModels = chain.map((id) => byId.get(id) ?? a.fallbacks.find((m) => m.id === id)).filter((m): m is AiModel => m != null);
  const addable = options.filter((o) => o.value !== primary && !chain.includes(o.value));
  const titleId = `ai-slot-${a.slot}`;
  // Foco tras reordenar/quitar (ADR-0010, WCAG 2.2): el botón activado puede quedar deshabilitado o desaparecer y el foco caería al <body>.
  type Ctl = 'up' | 'down' | 'remove';
  const controls = useRef(new Map<string, Partial<Record<Ctl, HTMLButtonElement | null>>>());
  const pendingFocus = useRef<{ id: string; ctl: Ctl } | 'add' | null>(null);
  const ctlRef = (id: string, ctl: Ctl) => (el: HTMLButtonElement | null) => {
    const entry = controls.current.get(id) ?? {};
    entry[ctl] = el;
    controls.current.set(id, entry);
  };
  useEffect(() => {
    const target = pendingFocus.current;
    if (!target) return;
    pendingFocus.current = null;
    if (target === 'add') document.getElementById(`${a.slot}-add`)?.focus();
    else controls.current.get(target.id)?.[target.ctl]?.focus();
  }, [chain, a.slot]);

  const save = async () => {
    setPending(true); setError(null);
    const temp = Number(temperature);
    if (!Number.isFinite(temp) || temp < 0 || temp > 2) { setError(t('temperature') + ': 0–2'); setPending(false); return; }
    const body: AiAssignmentUpdate = { primaryModelId: primary === NONE ? null : primary, fallbackModelIds: a.slot === 'EMBEDDING' ? [] : chain, temperature: temp, maxTokens: maxTokens ? Number(maxTokens) : null };
    try { await api.put(`platform/ai/assignments/${a.slot}`, body); toast({ title: t('assignmentSaved'), tone: 'success' }); router.refresh(); }
    catch (e) { setError(isApiError(e) && e.message ? e.message : te('generic')); } finally { setPending(false); }
  };
  const changePrimary = (v: string) => { setPrimary(v); setChain((c) => c.filter((id) => id !== v)); };
  const addFallback = (v: string) => { if (v !== NONE && chain.length < MAX_FALLBACKS && !chain.includes(v)) setChain([...chain, v]); };
  const removeFallback = (id: string) => {
    const i = chain.indexOf(id);
    const next = chain.filter((x) => x !== id);
    const neighbour = next[i] ?? next[i - 1];   // el siguiente ocupa el lugar; si era el último, el anterior
    pendingFocus.current = neighbour ? { id: neighbour, ctl: 'remove' } : 'add';
    setChain(next);
  };
  const move = (i: number, d: -1 | 1) => {
    const next = [...chain]; [next[i], next[i + d]] = [next[i + d]!, next[i]!];
    const j = i + d;
    // El mismo sentido si aún se puede seguir; si no (extremo de la lista), la flecha contraria.
    const same = d === -1 ? j > 0 : j < next.length - 1;
    pendingFocus.current = { id: next[j]!, ctl: d === -1 ? (same ? 'up' : 'down') : (same ? 'down' : 'up') };
    setChain(next);
  };
  const test = async () => {
    setTesting(true); setResults([]);
    const targets = [a.primary, ...a.fallbacks].filter((m): m is AiModel => m != null);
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
            {a.fallbacks.some((m) => !configured(m)) ? <span className="text-sm text-fg-muted">{t('fallbacks')}: {t('statusNoCredentials')}</span> : null}</div>
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {options.length === 0 ? <Alert tone="warning">{t('noActiveModels')}</Alert> : null}
          <Field htmlFor={`${a.slot}-primary`} label={t('primary')}>
            <Select id={`${a.slot}-primary`} value={primary} onValueChange={changePrimary} options={[{ value: NONE, label: t('statusNoModel') }, ...options]} />
          </Field>
          {a.slot === 'EMBEDDING' ? <p className="text-sm text-fg-muted">{t('slotNoFallbackEMBEDDING')}</p> : (
            <div className="grid gap-4">
              <div className="text-sm font-medium text-fg-default" id={`${a.slot}-chain`}>{t('fallbacks')}</div>
              <p className="text-sm text-fg-muted">{t('fallbacksHelp')}</p>
              {chainModels.length === 0 ? <p className="text-sm text-fg-muted">{t('noFallback')}</p> : (
                <ol aria-labelledby={`${a.slot}-chain`} className="grid gap-3">
                  {chainModels.map((m, i) => (
                    <li key={m.id} className="flex flex-wrap items-center gap-3">
                      <span className="min-w-0 flex-1 text-sm">{i + 1}. {m.label} · {t(PROVIDER_KEY[m.provider])}</span>
                      <Button ref={ctlRef(m.id, 'up')} size="sm" variant="secondary" aria-label={t('moveUp', { label: m.label })} disabled={i === 0} onClick={() => move(i, -1)}>↑</Button>
                      <Button ref={ctlRef(m.id, 'down')} size="sm" variant="secondary" aria-label={t('moveDown', { label: m.label })} disabled={i === chainModels.length - 1} onClick={() => move(i, 1)}>↓</Button>
                      <Button ref={ctlRef(m.id, 'remove')} size="sm" variant="ghost" aria-label={t('removeFallback', { label: m.label })} onClick={() => removeFallback(m.id)}>{t('remove')}</Button>
                    </li>
                  ))}
                </ol>
              )}
              {chain.length >= MAX_FALLBACKS ? <p className="text-sm text-fg-muted">{t('maxFallbacks', { max: MAX_FALLBACKS })}</p> : (
                <Field htmlFor={`${a.slot}-add`} label={t('addFallback')}>
                  <Select id={`${a.slot}-add`} value={NONE} onValueChange={addFallback} options={[{ value: NONE, label: t('addFallbackPlaceholder') }, ...addable]} />
                </Field>
              )}
            </div>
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
