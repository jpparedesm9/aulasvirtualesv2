'use client';
import { useTranslations } from 'next-intl';
import { AppLink } from '@/components/ui/app-link';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useState } from 'react';
import { UsersQuotaBanner } from './users-quota-banner';
import { PageHeader } from '@/components/app/page-header';
import { Avatar, Badge, Button, Pagination, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import { useApiQuery, useMe } from '@/lib/api/hooks';
import type { Entitlement } from '@/lib/billing/types';
import type { PageResponse, UserAccount } from '@/lib/api/types';
import { LazyCreateUserDialog } from './lazy-create-user-dialog';
import { LazyImportUsersDialog } from './lazy-import-users-dialog';
import { USER_STATUS_TONE } from './user-status';

const SIZE = 50;

export interface UsersTableProps {
  initial: PageResponse<UserAccount>;
  page: number;
  canManage: boolean;
  canManageRoles: boolean;
  /** Derecho del plan al cargar la página (de `me`); nulo = sin barra de uso. */
  entitlement?: Entitlement | null;
  /** `billing:manage`: el aviso de tope enlaza a «Plan y pagos» solo para quien administra el plan. */
  canManageBilling?: boolean;
}

export function UsersTable({ initial, page, canManage, canManageRoles, entitlement = null, canManageBilling = false }: UsersTableProps) {
  const t = useTranslations('admin.users');
  const tc = useTranslations('common');
  const tu = useTranslations('userImport');
  const navigate = useNavigate();
  const [creating, setCreating] = useState(false);
  const [mounted, setMounted] = useState(false);
  const [importing, setImporting] = useState(false);
  const [importMounted, setImportMounted] = useState(false);
  const { data = initial } = useApiQuery<PageResponse<UserAccount>>(['users', page], `tenant/users?page=${page}&size=${SIZE}`, { initialData: initial });
  // Tras abrir el diálogo de alta o el de importar, el uso se vuelve a leer (ambos invalidan `me` al crear cuentas).
  const live = useMe({ enabled: mounted || importMounted }).data?.entitlement ?? entitlement;
  const openCreate = () => { setMounted(true); setCreating(true); };
  const openImport = () => { setImportMounted(true); setImporting(true); };

  return (
    <>
      <PageHeader title={t('title')} description={t('description')}
        actions={canManage ? <><Button variant="secondary" onClick={openImport}>{tu('open')}</Button><Button onClick={openCreate}>{t('create')}</Button></> : null} />
      {live ? <div className="mb-7"><UsersQuotaBanner entitlement={live} canManageBilling={canManageBilling} /></div> : null}
      <Table stack>
        <TableHeader>
          <TableRow>
            <TableHead>{t('displayName')}</TableHead>
            <TableHead>{t('username')}</TableHead>
            <TableHead>{t('email')}</TableHead>
            <TableHead>{t('status')}</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {data.content.length === 0 ? <TableEmpty colSpan={4}>{t('empty')}</TableEmpty> : data.content.map((u) => (
            <TableRow key={u.id}>
              <TableCell primary className="font-medium">
                <AppLink href={`/admin/users/${u.id}`} className="inline-flex items-center gap-5 rounded-sm text-fg-link hover:underline focus-visible:focus-ring">
                  <Avatar name={u.displayName} size="sm" seed={u.id} />{u.displayName}
                <LinkPendingReporter />
                </AppLink>
              </TableCell>
              <TableCell label={t('username')} className="font-mono text-xs">{u.username}</TableCell>
              <TableCell label={t('email')}>{u.email}</TableCell>
              <TableCell label={t('status')}>
                <div className="flex flex-wrap items-center gap-3">
                  <Badge tone={USER_STATUS_TONE[u.status] ?? 'neutral'} dot>{t(`status${u.status}`)}</Badge>
                  {u.locked ? <Badge tone="danger">{t('locked')}</Badge> : null}
                </div>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {data.totalElements > 0 ? (
        <Pagination page={data.page} size={data.size} total={data.totalElements} onPageChange={(p) => navigate.push(p > 0 ? `?page=${p}` : '?')}
          labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
      ) : null}
      {canManage && mounted ? <LazyCreateUserDialog open={creating} onOpenChange={setCreating} canManageRoles={canManageRoles} canManageBilling={canManageBilling} /> : null}
      {canManage && importMounted ? <LazyImportUsersDialog open={importing} onOpenChange={setImporting} /> : null}
    </>
  );
}
