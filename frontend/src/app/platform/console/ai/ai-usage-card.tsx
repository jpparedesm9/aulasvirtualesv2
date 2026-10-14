'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Badge, Card, CardContent, CardDescription, CardHeader, CardTitle, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import type { AiUsage } from '@/lib/api/types';
import { PROVIDER_KEY } from './provider-key';

export function AiUsageCard({ usage }: { usage: AiUsage }) {
  const t = useTranslations('platformAi');
  const f = useFormatter();
  const pct = (n: number, total: number) => (total === 0 ? '—' : f.number(n / total, { style: 'percent', maximumFractionDigits: 0 }));
  return (
    <Card>
      <CardHeader><CardTitle>{t('usageTitle', { days: usage.days })}</CardTitle><CardDescription>{t('usageDescription')}</CardDescription></CardHeader>
      <CardContent className="grid gap-7">
        <Table>
          <TableHeader><TableRow>
            <TableHead>{t('usageModel')}</TableHead><TableHead>{t('usageCalls')}</TableHead><TableHead>{t('usageTokens')}</TableHead><TableHead>{t('usageCost')}</TableHead>
            <TableHead>{t('usageSpillover')}</TableHead><TableHead>{t('usageCache')}</TableHead><TableHead>{t('usageErrors')}</TableHead>
            <TableHead>{t('usageLatency')}</TableHead><TableHead>{t('usageQueue')}</TableHead><TableHead>{t('usageInFlight')}</TableHead>
          </TableRow></TableHeader>
          <TableBody>
            {usage.models.length === 0 ? <TableEmpty colSpan={10}>{t('usageEmpty')}</TableEmpty> : usage.models.map((m) => (
              <TableRow key={`${m.provider}:${m.modelId}`}>
                <TableCell><div className="font-medium">{m.modelId}</div><div className="text-xs text-fg-muted">{t(PROVIDER_KEY[m.provider])}{m.circuitOpen ? <> · <Badge tone="danger">{t('usageCircuitOpen')}</Badge></> : null}</div></TableCell>
                <TableCell>{f.number(m.calls)}</TableCell>
                <TableCell>{f.number(m.promptTokens)} / {f.number(m.completionTokens)} / {f.number(m.cachedTokens)}</TableCell>
                <TableCell>{f.number(m.costUsd, { maximumFractionDigits: 4 })}</TableCell>
                <TableCell>{pct(m.spilloverCalls, m.calls)}</TableCell>
                <TableCell>{pct(m.cacheCalls, m.calls)}</TableCell>
                <TableCell>{f.number(m.errorCalls)}</TableCell>
                <TableCell>{m.p50LatencyMs} / {m.p95LatencyMs}</TableCell>
                <TableCell>{m.p95QueueMs}</TableCell>
                <TableCell>{usage.inFlight[`${m.provider}:${m.modelId}`] ?? 0}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
        {usage.topTenants.length > 0 ? (
          <Table aria-label={t('usageTopTenants')}>
            <TableHeader><TableRow><TableHead>{t('usageTenant')}</TableHead><TableHead>{t('usageCalls')}</TableHead><TableHead>{t('usageCost')}</TableHead></TableRow></TableHeader>
            <TableBody>{usage.topTenants.map((x) => <TableRow key={x.tenantId}><TableCell>{x.tenantId}</TableCell><TableCell>{f.number(x.calls)}</TableCell><TableCell>{f.number(x.costUsd, { maximumFractionDigits: 4 })}</TableCell></TableRow>)}</TableBody>
          </Table>
        ) : null}
      </CardContent>
    </Card>
  );
}
