'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Badge, EmptyState, Link, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { PENDING_CANCELLATION_OVERDUE_HOURS, type PendingCancellation } from '@/lib/platform-billing/pending-cancellations';

/**
 * Bajas pedidas que PayPal aún no confirmó y cobros tardíos sin reembolsar (spec §4.7), la más antigua primero. Las de más de 24 horas
 * se destacan: el reintento automático debería haberlas resuelto y alguien tiene que mirarlas.
 */
export function PendingCancellationsView({ rows }: { rows: PendingCancellation[] }) {
  const t = useTranslations('platformPendingCancellations');
  const f = useFormatter();
  if (rows.length === 0) return <EmptyState illustration="empty" title={t('empty')} />;
  const origin = (r: PendingCancellation): string | null => {
    if (r.origin === null) return null;
    return t(`origins.${r.origin === 'SELF' ? (r.kind === 'PLAN' ? 'SELF_PLAN' : 'SELF_MEMBERSHIP') : r.origin}`);
  };
  return (
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead>{t('colTenant')}</TableHead><TableHead>{t('colKind')}</TableHead><TableHead>{t('colRequested')}</TableHead>
          <TableHead>{t('colOrigin')}</TableHead><TableHead>{t('colAge')}</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {rows.map((r) => {
          const overdue = r.ageHours >= PENDING_CANCELLATION_OVERDUE_HOURS;
          return (
            // requestedAt distingue dos cobros tardíos de la misma suscripción (su hora de cobro)
            <TableRow key={`${r.kind}-${r.subscriptionId ?? ''}-${r.tenantId}-${r.requestedAt}`}>
              <TableCell><Link href={`/console/billing/subscriptions/${r.tenantId}`} prefetch={false}>{r.tenantName}</Link></TableCell>
              <TableCell>{t(`kinds.${r.kind}`)}</TableCell>
              <TableCell>{f.dateTime(new Date(r.requestedAt), { dateStyle: 'medium', timeStyle: 'short' })}</TableCell>
              <TableCell className="text-fg-muted">{origin(r) ?? t('noOrigin')}</TableCell>
              <TableCell className="tabular-nums">
                {t('hours', { n: r.ageHours })}
                {overdue ? <> <Badge tone="warning" dot>{t('overdue')}</Badge></> : null}
              </TableCell>
            </TableRow>
          );
        })}
      </TableBody>
    </Table>
  );
}
