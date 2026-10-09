'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Badge, Card, CardContent, CardDescription, CardHeader, CardTitle, Switch, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { VideoProviderDto } from '@/lib/api/types';
import { formatBytes } from '@/lib/utils/datetime';

/** Permiso de Bunny Stream de la institución (ADR-0028). `initial` es null si no se pudo cargar: la ficha sigue y la tarjeta avisa. */
export function TenantVideoCard({ tenantId, initial }: { tenantId: string; initial: VideoProviderDto | null }) {
  const t = useTranslations('platformVideo');
  const { toast } = useToast();
  const switchId = useId();
  const helpId = useId();
  const [state, setState] = useState(initial);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const header = <CardHeader><CardTitle>{t('title')}</CardTitle><CardDescription>{t('body')}</CardDescription></CardHeader>;
  if (!state) return <Card>{header}<CardContent><Alert tone="danger">{t('loadError')}</Alert></CardContent></Card>;
  const change = async (enabled: boolean) => {
    setPending(true);
    setError(null);
    try {
      const saved = await api.put<VideoProviderDto>(`platform/tenants/${encodeURIComponent(tenantId)}/video-provider`, { bunnyEnabled: enabled });
      setState(saved);
      toast({ title: t(saved.bunnyEnabled ? 'enabledToast' : 'disabledToast'), tone: 'success' });
    } catch {
      setError(t('saveError'));
    } finally {
      setPending(false);
    }
  };
  return (
    <Card>
      {header}
      <CardContent className="grid gap-6">
        <Switch id={switchId} checked={state.bunnyEnabled} label={t('toggle')} aria-describedby={helpId}
          onCheckedChange={(v) => { if (!pending) void change(v); }} />
        <p id={helpId} className="text-sm text-fg-muted">{t('toggleHelp')}</p>
        {state.bunnyEnabled && !state.bunnyConfigured ? <Alert tone="warning">{t('notConfigured')}</Alert> : null}
        <div className="flex flex-wrap items-center gap-3 text-sm">
          <span className="text-fg-muted">{t('destination')}</span>
          <Badge tone={state.videoProvider === 'BUNNY' ? 'accent' : 'neutral'}>{t(`destination${state.videoProvider}`)}</Badge>
        </div>
        <p className="text-sm text-fg-muted">{t('maxHint', { max: formatBytes(state.s3MaxVideoBytes) })}</p>
        {error ? <Alert tone="danger">{error}</Alert> : null}
      </CardContent>
    </Card>
  );
}
