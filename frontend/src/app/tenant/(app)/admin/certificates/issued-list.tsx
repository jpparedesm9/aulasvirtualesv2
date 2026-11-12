'use client';
import { useLocale, useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Badge, Button, Field, Input, Pagination, Select, Skeleton, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, buttonVariants } from '@/components/ui';
import { issuedPdfHref } from '@/lib/certificates/admin-api';
import { useIssued } from '@/lib/certificates/admin-hooks';
import { formatDay } from '@/lib/certificates/dates';
import { downloadIssuedCsv } from '@/lib/certificates/csv';
import { ISSUED_PAGE_SIZE, type IssuedFilter, type IssuedItem } from '@/lib/certificates/types';
import { cn } from '@/lib/utils/cn';
import { LazyRevokeDialog } from './lazy';

const ALL = 'ALL';
const FIRST_PAGE: IssuedFilter = { q: '', status: '', from: '', to: '', page: 0 };

/** Lo emitido en toda la institución: búsqueda y filtros que se aplican con «Buscar» (siempre desde la primera página), tabla paginada, PDF y revocar. */
export function IssuedList() {
  const t = useTranslations('certificates.admin.issued');
  const tc = useTranslations('common');
  const locale = useLocale();
  const [draft, setDraft] = useState<Omit<IssuedFilter, 'page'>>({ q: '', status: '', from: '', to: '' });
  const [filter, setFilter] = useState<IssuedFilter>(FIRST_PAGE);
  const [revoking, setRevoking] = useState<IssuedItem | null>(null);
  const { data, isPending, isError, refetch } = useIssued(filter);
  const items = data?.items ?? [];

  const apply = (ev: FormEvent) => { ev.preventDefault(); setFilter({ ...draft, page: 0 }); };
  const date = (day: string) => formatDay(day, locale);
  const exportCsv = () => downloadIssuedCsv(items, { type: (k) => t(`types.${k}`), status: (s) => (s === 'VALID' ? t('valid') : t('revoked')), yes: 'si', no: 'no' }, t('csvName'));

  return (
    <div className="grid gap-6">
      <form role="search" onSubmit={apply} className="grid gap-5 sm:grid-cols-2 lg:grid-cols-[minmax(0,2fr)_repeat(3,minmax(0,1fr))_auto] lg:items-end">
        <Field htmlFor="ci-q" label={t('search')} className="sm:col-span-2 lg:col-span-1"><Input id="ci-q" value={draft.q} maxLength={100} autoComplete="off" onChange={(e) => setDraft({ ...draft, q: e.target.value })} /></Field>
        <Field htmlFor="ci-status" label={t('status')}>
          <Select id="ci-status" value={draft.status || ALL} onValueChange={(v) => setDraft({ ...draft, status: v === ALL ? '' : (v as IssuedFilter['status']) })}
            options={[{ value: ALL, label: t('all') }, { value: 'VALID', label: t('valid') }, { value: 'REVOKED', label: t('revoked') }]} />
        </Field>
        <Field htmlFor="ci-from" label={t('from')}><Input id="ci-from" type="date" value={draft.from} max={draft.to || undefined} onChange={(e) => setDraft({ ...draft, from: e.target.value })} /></Field>
        <Field htmlFor="ci-to" label={t('to')}><Input id="ci-to" type="date" value={draft.to} min={draft.from || undefined} onChange={(e) => setDraft({ ...draft, to: e.target.value })} /></Field>
        <div className="flex flex-wrap gap-4 sm:col-span-2 lg:col-span-1">
          <Button type="submit">{tc('search')}</Button>
          <Button variant="secondary" disabled={items.length === 0} onClick={exportCsv}>{t('exportCsv')}</Button>
        </div>
      </form>

      {isError && !data ? (
        <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void refetch()}>{tc('retry')}</Button>}>{t('loadFailed')}</Alert>
      ) : isPending ? <div className="grid gap-4" aria-hidden><Skeleton className="h-10" /><Skeleton className="h-10" /><Skeleton className="h-10" /></div> : (
        <>
          <Table stack>
            <TableHeader><TableRow>
              <TableHead>{t('code')}</TableHead><TableHead>{t('participant')}</TableHead><TableHead>{t('course')}</TableHead><TableHead>{t('type')}</TableHead>
              <TableHead>{t('issuedAt')}</TableHead><TableHead>{t('origin')}</TableHead><TableHead>{t('status')}</TableHead><TableHead>{tc('actions')}</TableHead>
            </TableRow></TableHeader>
            <TableBody>
              {items.length === 0 ? <TableEmpty colSpan={8}>{t('empty')}</TableEmpty> : items.map((c) => (
                <TableRow key={c.id}>
                  <TableCell primary className="font-mono text-xs">{c.code}</TableCell>
                  <TableCell label={t('participant')}>{c.participantName}</TableCell>
                  <TableCell label={t('course')}>{c.courseName}</TableCell>
                  <TableCell label={t('type')}>{t(`types.${c.type}`)}</TableCell>
                  <TableCell label={t('issuedAt')}>{date(c.issuedOn)}</TableCell>
                  <TableCell label={t('origin')}>{c.manual ? t('manual') : t('automatic')}</TableCell>
                  <TableCell label={t('status')}><Badge tone={c.status === 'VALID' ? 'success' : 'danger'}>{c.status === 'VALID' ? t('valid') : t('revoked')}</Badge></TableCell>
                  <TableCell label={tc('actions')}>
                    <div className="flex flex-wrap gap-3">
                      {/* Por el BFF: el servidor responde 302 a una URL firmada de corta vida y el navegador la sigue con la sesión. */}
                      <a href={issuedPdfHref(c.id)} target="_blank" rel="noopener noreferrer" aria-label={t('viewPdfOf', { code: c.code })} className={cn(buttonVariants({ variant: 'secondary', size: 'sm' }))}>{t('viewPdf')}</a>
                      {c.status === 'VALID' ? <Button size="sm" variant="secondary" aria-label={`${t('revoke')} ${c.code}`} onClick={() => setRevoking(c)}>{t('revoke')}</Button> : null}
                    </div>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          {(data?.total ?? 0) > ISSUED_PAGE_SIZE ? (
            <Pagination page={filter.page} size={ISSUED_PAGE_SIZE} total={data?.total ?? 0} onPageChange={(page) => setFilter({ ...filter, page })}
              labels={{ previous: tc('previous'), next: tc('next'), navigation: t('paginationLabel'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
          ) : null}
        </>
      )}
      {revoking ? <LazyRevokeDialog item={revoking} onClose={() => setRevoking(null)} /> : null}
    </div>
  );
}
