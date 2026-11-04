'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Badge, Card, CardContent, CardDescription, CardHeader, CardTitle, Switch, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { MeetingsDto } from '@/lib/api/types';

/**
 * Reuniones en la plataforma de una institución (spec 2026-11-03 §6). `initial` es null si no se pudo cargar: la ficha sigue y la tarjeta avisa.
 * Con RealtimeKit sin configurar solo se puede APAGAR: encender queda bloqueado, pero una institución que ya la tenía activa nunca queda atrapada.
 */
export function TenantMeetingsCard({ tenantId, configured, initial }: { tenantId: string; configured: boolean; initial: MeetingsDto | null }) {
  const t = useTranslations('platformVideo.meetings');
  const { toast } = useToast();
  const uid = useId();
  const [state, setState] = useState(initial);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const header = <CardHeader><CardTitle>{t('title')}</CardTitle><CardDescription>{t('description')}</CardDescription></CardHeader>;
  if (!state) return <Card>{header}<CardContent><Alert tone="danger">{t('loadError')}</Alert></CardContent></Card>;

  const change = async (enabled: boolean) => {
    if (pending) return;
    setPending(true);
    setError(null);
    try {
      setState(await api.put<MeetingsDto>(`platform/tenants/${encodeURIComponent(tenantId)}/meetings`, { enabled }));
      toast({ title: t('saved'), tone: 'success' });
    } catch {
      setError(t('error'));
    } finally {
      setPending(false);
    }
  };
  const blocked = !configured && !state.enabled;
  return (
    <Card>
      {header}
      <CardContent className="grid gap-5">
        <Switch id={`${uid}-meetings`} checked={state.enabled} label={t('switch')} disabled={pending || blocked}
          aria-describedby={blocked ? `${uid}-meetings-help` : undefined} onCheckedChange={(v) => void change(v)} />
        {blocked ? <p id={`${uid}-meetings-help`} className="text-sm text-fg-muted">{t('notConfigured')}</p> : null}
        <div className="flex flex-wrap items-center gap-3 text-sm">
          <Badge tone={state.enabled ? 'success' : 'neutral'}>{t(state.enabled ? 'enabled' : 'disabled')}</Badge>
        </div>
        {error ? <Alert tone="danger">{error}</Alert> : null}
      </CardContent>
    </Card>
  );
}
