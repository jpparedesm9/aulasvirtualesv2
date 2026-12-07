'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Badge, Card, CardContent, CardDescription, CardHeader, CardTitle, Select, Switch, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { MeetingProvider, MeetingsDto } from '@/lib/api/types';

const DEFAULT = 'DEFAULT';
const PROVIDERS: MeetingProvider[] = ['REALTIMEKIT', 'NEXORA'];

/**
 * Reuniones en la plataforma de una institución (spec 2026-11-03 §6; proveedor: spec 2026-12-06 §4.7). `initial` es null si no se pudo cargar: la ficha sigue y la tarjeta avisa.
 * Sin el proveedor efectivo configurado (RealtimeKit o Nexora) solo se puede APAGAR: encender queda bloqueado, pero una institución que ya la tenía activa nunca queda atrapada.
 * El PUT reemplaza todo el estado: cada cambio envía siempre `enabled` y `provider` juntos (`provider` null = el de la plataforma).
 */
export function TenantMeetingsCard({ tenantId, configured, nexoraConfigured = false, initial }: { tenantId: string; configured: boolean; nexoraConfigured?: boolean; initial: MeetingsDto | null }) {
  const t = useTranslations('platformVideo.meetings');
  const { toast } = useToast();
  const uid = useId();
  const [state, setState] = useState(initial);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const header = <CardHeader><CardTitle>{t('title')}</CardTitle><CardDescription>{t('description')}</CardDescription></CardHeader>;
  if (!state) return <Card>{header}<CardContent><Alert tone="danger">{t('loadError')}</Alert></CardContent></Card>;

  const change = async (next: { enabled: boolean; provider: MeetingProvider | null }) => {
    if (pending) return;
    setPending(true);
    setError(null);
    try {
      setState(await api.put<MeetingsDto>(`platform/tenants/${encodeURIComponent(tenantId)}/meetings`, next));
      toast({ title: t('saved'), tone: 'success' });
    } catch (e) {
      // 409: the server refuses to start relying on Nexora while it is not connected (key and «Conectar»).
      setError(isApiError(e) && e.status === 409 ? t('nexoraNotConnected') : t('error'));
    } finally {
      setPending(false);
    }
  };
  const effective = state.effectiveProvider ?? 'REALTIMEKIT';
  const providerReady = effective === 'NEXORA' ? nexoraConfigured : configured;
  const blocked = !providerReady && !state.enabled;
  const helpId = `${uid}-meetings-help`;
  const options = [{ value: DEFAULT, label: t('providerDefault') }, ...PROVIDERS.map((p) => ({ value: p, label: t(`provider${p}`) }))];
  return (
    <Card>
      {header}
      <CardContent className="grid gap-5">
        <Switch id={`${uid}-meetings`} checked={state.enabled} label={t('switch')} disabled={pending || blocked}
          aria-describedby={blocked ? helpId : undefined} onCheckedChange={(v) => void change({ enabled: v, provider: state.provider ?? null })} />
        {blocked ? <p id={helpId} className="text-sm text-fg-muted">{t(effective === 'NEXORA' ? 'nexoraNotConnected' : 'notConfigured')}</p> : null}
        <div className="grid gap-3">
          <label htmlFor={`${uid}-provider`} className="text-sm font-medium text-fg-primary">{t('providerLabel')}</label>
          <Select id={`${uid}-provider`} aria-describedby={`${uid}-provider-help`} disabled={pending} value={state.provider ?? DEFAULT} options={options}
            onValueChange={(v) => void change({ enabled: state.enabled, provider: v === DEFAULT ? null : (v as MeetingProvider) })} />
          <p id={`${uid}-provider-help`} className="text-sm text-fg-muted">{t('providerHelp')}</p>
        </div>
        <div className="flex flex-wrap items-center gap-3 text-sm">
          <Badge tone={state.enabled ? 'success' : 'neutral'}>{t(state.enabled ? 'enabled' : 'disabled')}</Badge>
          <Badge tone="accent">{t('effective', { provider: t(`provider${effective}`) })}</Badge>
        </div>
        {error ? <Alert tone="danger">{error}</Alert> : null}
      </CardContent>
    </Card>
  );
}
