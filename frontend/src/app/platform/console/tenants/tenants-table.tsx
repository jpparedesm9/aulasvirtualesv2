'use client';
import { MoreHorizontal } from 'lucide-react';
import { useTranslations } from 'next-intl';
import NextLink from 'next/link';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useState } from 'react';
import {
  AlertDialog, AlertDialogContent, Badge, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, IconButton, Pagination,
  Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast,
} from '@/components/ui';
import { api, useApiMutation, useApiQuery } from '@/lib/api/hooks';
import type { PageResponse, TenantInfo } from '@/lib/api/types';
import { STATUS_TONE } from './tenant-status';

type Action = 'suspend' | 'activate';
const SIZE = 50;

export function TenantsTable({ initial, page }: { initial: PageResponse<TenantInfo>; page: number }) {
  const t = useTranslations('platform');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const navigate = useNavigate();
  const { toast } = useToast();
  const [target, setTarget] = useState<{ tenant: TenantInfo; action: Action } | null>(null);
  const { data = initial } = useApiQuery<PageResponse<TenantInfo>>(['platform', 'tenants', page], `platform/tenants?page=${page}&size=${SIZE}`, { initialData: initial });
  const change = useApiMutation(({ id, action }: { id: string; action: Action }) => api.post<TenantInfo>(`platform/tenants/${encodeURIComponent(id)}/${action}`), [['platform', 'tenants']]);

  const confirm = async () => {
    if (!target) return;
    await change.mutateAsync({ id: target.tenant.id, action: target.action });
    toast({ title: target.action === 'suspend' ? t('suspended') : t('activated'), tone: 'success' });
    setTarget(null);
  };
  const suspending = target?.action === 'suspend';

  return (
    <>
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>{t('name')}</TableHead>
            <TableHead>{t('slug')}</TableHead>
            <TableHead>{t('host')}</TableHead>
            <TableHead>{t('status')}</TableHead>
            <TableHead><span className="sr-only">{tc('actions')}</span></TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {data.content.length === 0 ? <TableEmpty colSpan={5}>{t('noTenants')}</TableEmpty> : data.content.map((tenant) => (
            <TableRow key={tenant.id}>
              <TableCell className="font-medium"><NextLink href={`/console/tenants/${tenant.id}`} className="rounded-sm text-fg-link hover:underline focus-visible:focus-ring">{tenant.name}<LinkPendingReporter /></NextLink></TableCell>
              <TableCell className="font-mono text-xs">{tenant.slug}</TableCell>
              <TableCell>{tenant.primaryHostname}</TableCell>
              <TableCell><Badge tone={STATUS_TONE[tenant.status] ?? 'neutral'} dot>{t(`status${tenant.status}`)}</Badge></TableCell>
              <TableCell className="text-right">
                <DropdownMenu>
                  <DropdownMenuTrigger asChild><IconButton label={`${tc('actions')}: ${tenant.name}`} variant="ghost" size="sm"><MoreHorizontal className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton></DropdownMenuTrigger>
                  <DropdownMenuContent align="end">
                    {tenant.status !== 'SUSPENDED' ? <DropdownMenuItem tone="danger" onSelect={() => setTarget({ tenant, action: 'suspend' })}>{t('suspend')}</DropdownMenuItem> : null}
                    {tenant.status !== 'ACTIVE' ? <DropdownMenuItem onSelect={() => setTarget({ tenant, action: 'activate' })}>{t('activate')}</DropdownMenuItem> : null}
                  </DropdownMenuContent>
                </DropdownMenu>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {data.totalElements > 0 ? (
        <Pagination page={data.page} size={data.size} total={data.totalElements} onPageChange={(p) => navigate.push(p > 0 ? `?page=${p}` : '?')}
          labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
      ) : null}
      <AlertDialog open={target !== null} onOpenChange={(o) => { if (!o) setTarget(null); }}>
        {target ? (
          <AlertDialogContent tone={suspending ? 'danger' : 'default'} title={suspending ? t('suspendConfirm') : t('activateConfirm')}
            description={<><span className="block font-medium text-fg-primary">{target.tenant.name}</span>{suspending ? t('suspendBody') : t('activateBody')}</>}
            confirmLabel={suspending ? t('suspend') : t('activate')} cancelLabel={tc('cancel')} onConfirm={confirm}
            onError={() => toast({ title: te('generic'), tone: 'danger' })} />
        ) : null}
      </AlertDialog>
    </>
  );
}
