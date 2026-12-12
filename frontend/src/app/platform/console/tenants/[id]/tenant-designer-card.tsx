'use client';
/**
 * File: tenant-designer-card.tsx
 * Platform console card that switches the class designer on or off for one institution (spec 2026-12-11 §5.9).
 */
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Alert, Badge, Card, CardContent, CardDescription, CardHeader, CardTitle, Switch, useToast } from '@/components/ui';
import { api } from '@/lib/api/client';
import type { DesignerAccessDto } from '@/lib/api/types';

/**
 * Function: TenantDesignerCard
 * Renders the «Diseñador de clases con IA» switch of an institution. While the journey is under construction only
 * institutions with the switch on see it.
 *
 * Parameters:
 *   tenantId - The institution being edited.
 *   initial - The state read on the server, or null when it could not be loaded: the page goes on and the card shows a notice instead of a switch (no blind writes).
 *
 * Returns:
 *   The card; a failed PUT shows an alert and the switch keeps its previous value.
 */
export function TenantDesignerCard({ tenantId, initial }: { tenantId: string; initial: DesignerAccessDto | null }) {
  const t = useTranslations('platformDesigner');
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
      setState(await api.put<DesignerAccessDto>(`platform/tenants/${encodeURIComponent(tenantId)}/designer`, { enabled }));
      toast({ title: t('saved'), tone: 'success' });
    } catch {
      setError(t('error'));
    } finally {
      setPending(false);
    }
  };
  return (
    <Card>
      {header}
      <CardContent className="grid gap-5">
        <Switch id={`${uid}-designer`} checked={state.enabled} label={t('switch')} disabled={pending} onCheckedChange={(v) => void change(v)} />
        <div className="flex flex-wrap items-center gap-3 text-sm">
          <Badge tone={state.enabled ? 'success' : 'neutral'}>{t(state.enabled ? 'enabled' : 'disabled')}</Badge>
        </div>
        {error ? <Alert tone="danger">{error}</Alert> : null}
      </CardContent>
    </Card>
  );
}
