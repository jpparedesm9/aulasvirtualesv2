'use client';
import { useFormatter, useTranslations } from 'next-intl';
import NextLink from 'next/link';
import { usePathname } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import { Badge, EmptyState, Field, Input, Select, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import type { TenantSubscriptionRow } from '@/lib/api/types';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { useNavigate } from '@/lib/nav/use-navigate';
import { STATUS_TONE } from '@/lib/platform-billing/format';
import { useSubscriptions } from '@/lib/platform-billing/hooks';
import { PAGE_SIZE, qs, SUBSCRIPTION_STATUS_FILTERS } from '@/lib/platform-billing/query';
import { BillingPager } from '../billing-pager';

const ALL = 'ALL';
const SEARCH_DELAY_MS = 350;

export interface SubscriptionsViewProps { initial: TenantSubscriptionRow[]; status: string; query: string; page: number }

/** Suscripciones por institución. El estado vive en la URL (la página de servidor pide con ella): los filtros solo la reescriben. */
export function SubscriptionsView({ initial, status, query, page }: SubscriptionsViewProps) {
  const t = useTranslations('platformBilling');
  const f = useFormatter();
  const navigate = useNavigate();
  const pathname = usePathname();
  const [text, setText] = useState(query);
  const params = { status: status || undefined, query: query || undefined, page, size: PAGE_SIZE };
  const { data: rows = initial } = useSubscriptions(params, initial);

  const go = (next: { status?: string; query?: string; page?: number }) => {
    const n = { status, query, page: 0, ...next };
    navigate.replace(`${pathname}${qs({ status: n.status || undefined, query: n.query || undefined, page: n.page || undefined })}`);
  };
  // El buscador espera a que se deje de escribir antes de reescribir la URL.
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => clearTimeout(timer.current), []);
  const onSearch = (value: string) => {
    setText(value);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => go({ query: value.trim(), page: 0 }), SEARCH_DELAY_MS);
  };

  const statusLabel = (s: TenantSubscriptionRow['tenant']['status']) => t(`status${s ?? 'FREE'}`);
  const filtered = Boolean(status || query);

  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-2 lg:max-w-2xl">
        <Field htmlFor="sub-status" label={t('filterStatus')}>
          <Select id="sub-status" value={status || ALL} onValueChange={(v) => go({ status: v === ALL ? '' : v, page: 0 })}
            options={[{ value: ALL, label: t('filterStatusAll') }, ...SUBSCRIPTION_STATUS_FILTERS.map((s) => ({ value: s, label: t(`status${s}`) }))]} />
        </Field>
        <Field htmlFor="sub-query" label={t('filterQuery')}>
          <Input id="sub-query" type="search" autoComplete="off" placeholder={t('filterQueryPlaceholder')} value={text} onChange={(e) => onSearch(e.target.value)} />
        </Field>
      </div>

      {rows.length === 0 ? (
        <EmptyState illustration={filtered ? 'search' : 'empty'} title={filtered ? t('subsEmptyFiltered') : t('subsEmpty')} description={filtered ? t('subsEmptyFilteredBody') : undefined} />
      ) : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{t('colTenant')}</TableHead>
              <TableHead>{t('colPlan')}</TableHead>
              <TableHead>{t('colPeriod')}</TableHead>
              <TableHead>{t('colStatus')}</TableHead>
              <TableHead>{t('colUsedUsers')}</TableHead>
              <TableHead>{t('colRenewal')}</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {rows.map(({ tenant, usedUsers, exempt }) => (
              <TableRow key={tenant.tenantId}>
                <TableCell className="font-medium">
                  <NextLink href={`/console/billing/subscriptions/${tenant.tenantId}`} className="rounded-sm text-fg-link hover:underline focus-visible:focus-ring">{tenant.name}<LinkPendingReporter /></NextLink>
                  <span className="block font-mono text-xs font-normal text-fg-muted">{tenant.slug}</span>
                </TableCell>
                <TableCell className="font-mono text-xs">{tenant.planCode}</TableCell>
                <TableCell>{tenant.period ? t(`period${tenant.period}`) : '—'}</TableCell>
                <TableCell>
                  <span className="inline-flex flex-wrap items-center gap-2">
                    <Badge tone={tenant.status ? STATUS_TONE[tenant.status] : 'neutral'} dot>{statusLabel(tenant.status)}</Badge>
                    {exempt ? <Badge tone="info" size="sm">{t('exemptBadge')}</Badge> : null}
                  </span>
                </TableCell>
                <TableCell className="tabular-nums">{tenant.maxUsers === null ? t('usersUnlimited', { used: usedUsers }) : `${usedUsers}/${tenant.maxUsers}`}</TableCell>
                <TableCell>
                  {tenant.currentPeriodEnd ? f.dateTime(new Date(tenant.currentPeriodEnd), { dateStyle: 'medium' }) : '—'}
                  {tenant.cancelAtPeriodEnd ? <span className="block text-xs text-fg-muted">{t('cancelsAtEnd')}</span> : null}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      <BillingPager page={page} count={rows.length} size={PAGE_SIZE} onPageChange={(p) => go({ page: p })} />
    </div>
  );
}
