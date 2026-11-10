'use client';
import { AppLink } from '@/components/ui/app-link';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { Button, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { CohortDto } from '@/lib/api/types';
import { LazyCohortDialog } from './lazy';

export function CohortsView({ initial, canManage }: { initial: CohortDto[]; canManage: boolean }) {
  const t = useTranslations('cohorts');
  const { data = initial } = useApiQuery<CohortDto[]>(['cohorts'], 'tenant/cohorts', { initialData: initial });
  const [creating, setCreating] = useState(false);
  const [mounted, setMounted] = useState(false);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} actions={canManage ? <Button onClick={() => { setMounted(true); setCreating(true); }}>{t('create')}</Button> : null} />
      <Table stack>
        <TableHeader><TableRow><TableHead>{t('name')}</TableHead><TableHead>{t('idNumber')}</TableHead><TableHead>{t('members')}</TableHead></TableRow></TableHeader>
        <TableBody>
          {data.length === 0 ? <TableEmpty colSpan={3}>{t('empty')}</TableEmpty> : data.map((c) => (
            <TableRow key={c.id}>
              <TableCell primary className="font-medium"><AppLink href={`/admin/cohorts/${c.id}`} className="rounded-sm text-fg-link hover:underline focus-visible:focus-ring">{c.name}<LinkPendingReporter /></AppLink></TableCell>
              <TableCell label={t('idNumber')} className="font-mono text-xs">{c.idNumber ?? '—'}</TableCell>
              <TableCell label={t('members')}>{c.memberCount}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {canManage && mounted ? <LazyCohortDialog open={creating} onOpenChange={setCreating} cohort={null} /> : null}
    </>
  );
}
