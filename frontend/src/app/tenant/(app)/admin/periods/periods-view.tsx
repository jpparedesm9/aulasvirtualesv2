'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { Badge, Button, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { periodErrorMessage } from '@/lib/periods/errors';
import { usePeriods, useSetPeriodStatus } from '@/lib/periods/hooks';
import type { PeriodDto, PeriodStatus } from '@/lib/periods/types';
import { LazyCloseBlockInPeriodDialog, LazyClosePeriodDialog, LazyDeletePeriodDialog, LazyPeriodDialog } from './lazy';

const TONE: Record<PeriodStatus, 'info' | 'success' | 'neutral'> = { PLANNED: 'info', ACTIVE: 'success', CLOSED: 'neutral' };

export function PeriodsView({ initial }: { initial: PeriodDto[] }) {
  const t = useTranslations('periods');
  const te = useTranslations('periods.errors');
  const tc = useTranslations('common');
  const format = useFormatter();
  const { toast } = useToast();
  const { data = initial } = usePeriods({ initialData: initial });
  const setStatus = useSetPeriodStatus();
  // Los diálogos se montan tras el primer uso (están en `lazy.tsx`); `editing === null` con `dialogOpen` es «Nuevo periodo».
  const [dialogMounted, setDialogMounted] = useState(false);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [editing, setEditing] = useState<PeriodDto | null>(null);
  const [closing, setClosing] = useState<PeriodDto | null>(null);
  const [deleting, setDeleting] = useState<PeriodDto | null>(null);
  // «Cerrar un bloque en todos los cursos» (calificador): la página ya exige `period:manage`, que es lo que pide la acción.
  const [closingBlock, setClosingBlock] = useState<PeriodDto | null>(null);

  const openDialog = (p: PeriodDto | null) => { setEditing(p); setDialogMounted(true); setDialogOpen(true); };
  const date = (iso: string) => format.dateTime(new Date(`${iso}T00:00:00Z`), { dateStyle: 'medium', timeZone: 'UTC' });
  const dates = (p: PeriodDto) => p.startsOn && p.endsOn ? `${date(p.startsOn)} – ${date(p.endsOn)}`
    : p.startsOn ? t('from', { date: date(p.startsOn) }) : p.endsOn ? t('until', { date: date(p.endsOn) }) : '—';
  const change = (p: PeriodDto, status: PeriodStatus) => setStatus.mutate({ id: p.id, status }, {
    onSuccess: () => toast({ title: status === 'ACTIVE' ? (p.status === 'CLOSED' ? t('reopened') : t('activated')) : t('closed'), tone: 'success' }),
    onError: (e) => toast({ title: periodErrorMessage(e, te, te('generic')), tone: 'danger' }),
  });

  return (
    <>
      <PageHeader title={t('title')} description={t('description')} actions={<Button onClick={() => openDialog(null)}>{t('create')}</Button>} />
      <Table stack>
        <TableHeader><TableRow>
          <TableHead>{t('name')}</TableHead><TableHead>{t('code')}</TableHead><TableHead>{t('dates')}</TableHead><TableHead>{t('statusCol')}</TableHead><TableHead>{t('courses')}</TableHead><TableHead>{tc('actions')}</TableHead>
        </TableRow></TableHeader>
        <TableBody>
          {data.length === 0 ? <TableEmpty colSpan={6}>{t('empty')}</TableEmpty> : data.map((p) => (
            <TableRow key={p.id}>
              <TableCell primary className="font-medium">{p.name}</TableCell>
              <TableCell label={t('code')} className="font-mono text-xs">{p.code ?? '—'}</TableCell>
              <TableCell label={t('dates')}>{dates(p)}</TableCell>
              <TableCell label={t('statusCol')}><Badge tone={TONE[p.status]}>{t(`status.${p.status}`)}</Badge></TableCell>
              <TableCell label={t('courses')}>{p.courseCount ?? '—'}</TableCell>
              <TableCell label={tc('actions')}>
                <div className="flex flex-wrap gap-3">
                  <Button size="sm" variant="secondary" aria-label={`${tc('edit')} ${p.name}`} onClick={() => openDialog(p)}>{tc('edit')}</Button>
                  {p.status === 'PLANNED' ? <Button size="sm" variant="secondary" aria-label={`${t('activate')} ${p.name}`} loading={setStatus.isPending && setStatus.variables?.id === p.id} onClick={() => change(p, 'ACTIVE')}>{t('activate')}</Button> : null}
                  {p.status === 'ACTIVE' ? <Button size="sm" variant="secondary" aria-label={`${t('close')} ${p.name}`} onClick={() => setClosing(p)}>{t('close')}</Button> : null}
                  {p.status === 'ACTIVE' ? <Button size="sm" variant="secondary" aria-label={t('closeBlock.actionOf', { name: p.name })} onClick={() => setClosingBlock(p)}>{t('closeBlock.action')}</Button> : null}
                  {p.status === 'CLOSED' ? <Button size="sm" variant="secondary" aria-label={`${t('reopen')} ${p.name}`} loading={setStatus.isPending && setStatus.variables?.id === p.id} onClick={() => change(p, 'ACTIVE')}>{t('reopen')}</Button> : null}
                  {p.courseCount === 0 ? <Button size="sm" variant="secondary" aria-label={`${tc('delete')} ${p.name}`} onClick={() => setDeleting(p)}>{tc('delete')}</Button> : null}
                </div>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {dialogMounted ? <LazyPeriodDialog key={editing?.id ?? 'new'} open={dialogOpen} onOpenChange={setDialogOpen} period={editing} /> : null}
      {closing ? <LazyClosePeriodDialog period={closing} onClose={() => setClosing(null)} /> : null}
      {deleting ? <LazyDeletePeriodDialog period={deleting} onClose={() => setDeleting(null)} /> : null}
      {closingBlock ? <LazyCloseBlockInPeriodDialog period={closingBlock} onClose={() => setClosingBlock(null)} /> : null}
    </>
  );
}
