'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Badge, Card, CardContent, CardDescription, CardHeader, CardTitle, Select, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { VideoProviderChoice, VideoProviderDto } from '@/lib/api/types';
import { formatBytes } from '@/lib/utils/datetime';

const DEFAULT = 'DEFAULT';
const CHOICES: VideoProviderChoice[] = ['S3', 'BUNNY', 'VIDEO_SERVICE'];

/** Proveedor de vídeo de la institución (spec 2026-10-27 §3.2). `initial` es null si no se pudo cargar: la ficha sigue y la tarjeta avisa. */
export function TenantVideoCard({ tenantId, initial }: { tenantId: string; initial: VideoProviderDto | null }) {
  const t = useTranslations('platformVideo');
  const { toast } = useToast();
  const selectId = useId();
  const helpId = useId();
  const [state, setState] = useState(initial);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const header = <CardHeader><CardTitle>{t('title')}</CardTitle><CardDescription>{t('body')}</CardDescription></CardHeader>;
  if (!state) return <Card>{header}<CardContent><Alert tone="danger">{t('loadError')}</Alert></CardContent></Card>;
  const change = async (value: string) => {
    if (pending) return;
    setPending(true);
    setError(null);
    try {
      const videoProvider = value === DEFAULT ? null : (value as VideoProviderChoice);
      const saved = await api.put<VideoProviderDto>(`platform/tenants/${encodeURIComponent(tenantId)}/video-provider`, { videoProvider });
      setState(saved);
      toast({ title: t('savedToast', { provider: t(`destination${saved.effectiveProvider}`) }), tone: 'success' });
    } catch {
      setError(t('saveError'));
    } finally {
      setPending(false);
    }
  };
  const options = [
    { value: DEFAULT, label: t('optionDefault', { effective: t(`destination${state.effectiveProvider}`) }) },
    ...CHOICES.map((c) => ({ value: c, label: t(`option${c}`) })),
  ];
  const chosen = state.videoProvider;
  return (
    <Card>
      {header}
      <CardContent className="grid gap-6">
        <div className="grid gap-3">
          <label htmlFor={selectId} className="text-sm font-medium text-fg-primary">{t('selectLabel')}</label>
          <Select id={selectId} aria-describedby={helpId} disabled={pending} value={chosen ?? DEFAULT} options={options} onValueChange={(v) => void change(v)} />
          <p id={helpId} className="text-sm text-fg-muted">{t('selectHelp')}</p>
        </div>
        {chosen === 'BUNNY' && !state.bunnyConfigured ? <Alert tone="warning">{t('notConfigured')}</Alert> : null}
        {chosen === 'VIDEO_SERVICE' && !state.videoServiceConfigured ? <Alert tone="warning">{t('notConfiguredVideoService')}</Alert> : null}
        <div className="flex flex-wrap items-center gap-3 text-sm">
          <span className="text-fg-muted">{t('destination')}</span>
          <Badge tone={state.effectiveProvider === 'S3' ? 'neutral' : 'accent'}>{t(`destination${state.effectiveProvider}`)}</Badge>
        </div>
        <p className="text-sm text-fg-muted">{t('maxHint', { max: formatBytes(state.s3MaxVideoBytes), serviceMax: formatBytes(state.videoServiceMaxVideoBytes) })}</p>
        {error ? <Alert tone="danger">{error}</Alert> : null}
      </CardContent>
    </Card>
  );
}
