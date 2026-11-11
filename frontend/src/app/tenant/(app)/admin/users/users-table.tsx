'use client';
import { useTranslations } from 'next-intl';
import { AppLink } from '@/components/ui/app-link';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useState } from 'react';
import { UsersQuotaBanner } from './users-quota-banner';
import { PageHeader } from '@/components/app/page-header';
import { Avatar, Badge, Button, Checkbox, Pagination, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { api, useApiMutation, useApiQuery, useMe } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { Entitlement } from '@/lib/billing/types';
import type { PageResponse, UserAccount } from '@/lib/api/types';
import { LazyCreateUserDialog } from './lazy-create-user-dialog';
import { LazyImportUsersDialog } from './lazy-import-users-dialog';
import { USER_STATUS_TONE } from './user-status';

const SIZE = 50;

export interface UsersTableProps {
  initial: PageResponse<UserAccount>;
  page: number;
  /** Filtro «Nunca han entrado» (parámetro `neverLoggedIn` de la URL). */
  neverLoggedIn?: boolean;
  canManage: boolean;
  canManageRoles: boolean;
  /** Derecho del plan al cargar la página (de `me`); nulo = sin barra de uso. */
  entitlement?: Entitlement | null;
  /** `billing:manage`: el aviso de tope enlaza a «Plan y pagos» solo para quien administra el plan. */
  canManageBilling?: boolean;
}

export function UsersTable({ initial, page, neverLoggedIn = false, canManage, canManageRoles, entitlement = null, canManageBilling = false }: UsersTableProps) {
  const t = useTranslations('admin.users');
  const tc = useTranslations('common');
  const tu = useTranslations('userImport');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const navigate = useNavigate();
  const [creating, setCreating] = useState(false);
  const [mounted, setMounted] = useState(false);
  const [importing, setImporting] = useState(false);
  const [importMounted, setImportMounted] = useState(false);
  const [selected, setSelected] = useState<ReadonlySet<string>>(new Set());
  const { data = initial } = useApiQuery<PageResponse<UserAccount>>(['users', page, neverLoggedIn], `tenant/users?page=${page}&size=${SIZE}${neverLoggedIn ? '&neverLoggedIn=true' : ''}`, { initialData: initial });
  const welcome = useApiMutation<{ queued: number; skipped: number }, string[]>(
    (userIds) => api.post('tenant/users/welcome', { userIds }), [],
    {
      onSuccess: (r) => { setSelected(new Set()); toast({ title: t('welcomeResult', { queued: r.queued, skipped: r.skipped }), tone: 'success' }); },
      onError: (e) => toast({ title: isApiError(e) && e.message ? e.message : te('generic'), tone: 'danger' }),
    });
  const href = (p: number, never: boolean) => { const q = [p > 0 ? `page=${p}` : '', never ? 'neverLoggedIn=true' : ''].filter(Boolean).join('&'); return `?${q}`; };
  const ids = data.content.map((u) => u.id);
  const allSelected = ids.length > 0 && ids.every((id) => selected.has(id));
  const toggle = (id: string, on: boolean) => setSelected((prev) => { const next = new Set(prev); if (on) next.add(id); else next.delete(id); return next; });
  // Tras abrir el diálogo de alta o el de importar, el uso se vuelve a leer (ambos invalidan `me` al crear cuentas).
  const live = useMe({ enabled: mounted || importMounted }).data?.entitlement ?? entitlement;
  const openCreate = () => { setMounted(true); setCreating(true); };
  const openImport = () => { setImportMounted(true); setImporting(true); };

  return (
    <>
      <PageHeader title={t('title')} description={t('description')}
        actions={canManage ? <><Button variant="secondary" onClick={openImport}>{tu('open')}</Button><Button onClick={openCreate}>{t('create')}</Button></> : null} />
      <div className="mb-5 flex flex-wrap items-center justify-between gap-5">
        <Checkbox id="users-never-logged-in" checked={neverLoggedIn} onCheckedChange={(on) => navigate.push(href(0, on))} label={t('neverLoggedIn')} />
        {canManage && selected.size > 0 ? (
          <div className="flex items-center gap-5">
            <span className="text-sm text-fg-muted" role="status">{t('selectedCount', { count: selected.size })}</span>
            <Button loading={welcome.isPending} onClick={() => welcome.mutate([...selected])}>{t('welcomeAction')}</Button>
          </div>
        ) : null}
      </div>
      {live ? <div className="mb-7"><UsersQuotaBanner entitlement={live} canManageBilling={canManageBilling} /></div> : null}
      <Table stack>
        <TableHeader>
          <TableRow>
            {canManage ? <TableHead className="w-9"><Checkbox id="users-select-all" checked={allSelected} onCheckedChange={(on) => setSelected(on ? new Set(ids) : new Set())} label={<span className="sr-only">{t('selectAll')}</span>} /></TableHead> : null}
            <TableHead>{t('displayName')}</TableHead>
            <TableHead>{t('username')}</TableHead>
            <TableHead>{t('email')}</TableHead>
            <TableHead>{t('status')}</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {data.content.length === 0 ? <TableEmpty colSpan={canManage ? 5 : 4}>{t('empty')}</TableEmpty> : data.content.map((u) => (
            <TableRow key={u.id} selected={selected.has(u.id)}>
              {canManage ? <TableCell><Checkbox id={`users-select-${u.id}`} checked={selected.has(u.id)} onCheckedChange={(on) => toggle(u.id, on)} label={<span className="sr-only">{t('selectUser', { name: u.displayName })}</span>} /></TableCell> : null}
              <TableCell primary className="font-medium">
                <AppLink href={`/admin/users/${u.id}`} className="inline-flex items-center gap-5 rounded-sm text-fg-link hover:underline focus-visible:focus-ring">
                  <Avatar name={u.displayName} size="sm" seed={u.id} />{u.displayName}
                <LinkPendingReporter />
                </AppLink>
              </TableCell>
              <TableCell label={t('username')} className="font-mono text-xs [overflow-wrap:anywhere]">{u.username}</TableCell>
              <TableCell label={t('email')} className="[overflow-wrap:anywhere]">{u.email}</TableCell>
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
        <Pagination page={data.page} size={data.size} total={data.totalElements} onPageChange={(p) => navigate.push(href(p, neverLoggedIn))}
          labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
      ) : null}
      {canManage && mounted ? <LazyCreateUserDialog open={creating} onOpenChange={setCreating} canManageRoles={canManageRoles} canManageBilling={canManageBilling} /> : null}
      {canManage && importMounted ? <LazyImportUsersDialog open={importing} onOpenChange={setImporting} /> : null}
    </>
  );
}
