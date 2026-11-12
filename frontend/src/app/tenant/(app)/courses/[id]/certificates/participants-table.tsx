'use client';
import { useTranslations } from 'next-intl';
import { useMemo, useState } from 'react';
import { Alert, Badge, Button, Checkbox, EmptyState, Field, Select, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { downloadParticipantsCsv } from '@/lib/certificates/csv';
import { certificateErrorMessage } from '@/lib/certificates/errors';
import { useCertificateParticipants, useEndorse } from '@/lib/certificates/hooks';
import type { Outcome, StateFilter } from '@/lib/certificates/types';
import { GroupFilter } from '../group-filter';

const STATES: Array<{ value: StateFilter; outcome: Outcome | null }> = [
  { value: 'all', outcome: null }, { value: 'qualified', outcome: 'QUALIFIED' }, { value: 'awaiting-endorsement', outcome: 'AWAITING_ENDORSEMENT' },
  { value: 'awaiting-grading', outcome: 'AWAITING_GRADING' }, { value: 'in-progress', outcome: 'IN_PROGRESS' }, { value: 'not-reached', outcome: 'NOT_REACHED' },
];
const TONES: Record<Outcome, 'success' | 'info' | 'warning' | 'neutral' | 'danger'> = {
  QUALIFIED: 'success', AWAITING_ENDORSEMENT: 'info', AWAITING_GRADING: 'warning', IN_PROGRESS: 'neutral', NOT_REACHED: 'danger', NOT_ENABLED: 'neutral',
};

/** Estado con texto además de color; «sin tipo activo» es solo un guion. */
function OutcomeBadge({ outcome }: { outcome: Outcome }) {
  const t = useTranslations('certificates.outcome');
  if (outcome === 'NOT_ENABLED') return <span aria-label={t('NOT_ENABLED')} className="text-fg-muted">—</span>;
  return <Badge tone={TONES[outcome]} dot>{t(outcome)}</Badge>;
}

/** Lista de estudiantes con su estado, visto bueno en bloque sobre la selección y exportación a CSV. */
export function ParticipantsTable({ courseId, courseName }: { courseId: string; courseName: string }) {
  const t = useTranslations('certificates');
  const tl = useTranslations('certificates.list');
  const tcol = useTranslations('certificates.col');
  const te = useTranslations('certificates.errors');
  const tc = useTranslations('common');
  const [group, setGroup] = useState<string | null>(null);
  const [state, setState] = useState<StateFilter>('all');
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [notice, setNotice] = useState<string | null>(null);
  const { data, isPending, isError, refetch } = useCertificateParticipants(courseId, { group, state });
  const endorse = useEndorse(courseId);
  const rows = useMemo(() => data?.rows ?? [], [data]);
  // Solo cuenta lo que se ve: al filtrar, lo marcado que ya no está en la lista no se envía.
  const selected = rows.filter((r) => picked.has(r.userId)).map((r) => r.userId);
  const all = rows.length > 0 && selected.length === rows.length;
  const enrolment = (s: string) => t(`enrolment.${s}`);

  const toggle = (id: string, on: boolean) => setPicked((cur) => { const next = new Set(cur); if (on) next.add(id); else next.delete(id); return next; });
  const toggleAll = (on: boolean) => setPicked(on ? new Set(rows.map((r) => r.userId)) : new Set());
  const run = (endorsed: boolean) => {
    setNotice(null);
    endorse.mutate({ userIds: selected, endorsed }, { onSuccess: (res) => { setPicked(new Set()); setNotice(tl('endorsedDone', { count: res.changed })); } });
  };
  const percent = (p: number | null | undefined) => (p === null || p === undefined ? '—' : `${p}%`);

  return (
    <div className="grid gap-5">
      {data?.restricted ? <Alert tone="info">{t('restricted')}</Alert> : null}
      <div className="flex flex-wrap items-end gap-5">
        <GroupFilter courseId={courseId} value={group} onChange={(g) => { setGroup(g); setPicked(new Set()); }} />
        <Field htmlFor="state-filter" label={tl('state')} className="w-full sm:w-64">
          <Select id="state-filter" value={state} onValueChange={(v) => { setState(v as StateFilter); setPicked(new Set()); }}
            options={STATES.map((s) => ({ value: s.value, label: s.outcome ? t(`outcome.${s.outcome}`) : tl('allStates') }))} />
        </Field>
        <Button variant="secondary" disabled={rows.length === 0}
          onClick={() => downloadParticipantsCsv(rows, enrolment, tl('exportFile', { course: courseName }))}>{tl('export')}</Button>
      </div>

      {isPending ? <Skeleton className="h-32" /> : isError ? (
        <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => refetch()}>{tc('retry')}</Button>}>{tl('loadError')}</Alert>
      ) : rows.length === 0 ? (
        <EmptyState title={group !== null || state !== 'all' ? tl('emptyFiltered') : tl('empty')} />
      ) : (
        <>
          <div className="flex flex-wrap items-center gap-5">
            <Checkbox id="cert-select-all" checked={all ? true : selected.length > 0 ? 'indeterminate' : false} onCheckedChange={toggleAll} label={tl('selectAll')} />
            <p role="status" className="text-sm text-fg-muted empty:hidden">{selected.length > 0 ? tl('selected', { count: selected.length }) : null}</p>
            <Button size="sm" disabled={selected.length === 0 || endorse.isPending} onClick={() => run(true)}>{tl('endorse')}</Button>
            <Button size="sm" variant="secondary" disabled={selected.length === 0 || endorse.isPending} onClick={() => run(false)}>{tl('unendorse')}</Button>
          </div>
          {endorse.isError ? <Alert tone="danger">{certificateErrorMessage(endorse.error, te, te('generic'))}</Alert> : null}
          <p role="status" className="text-sm text-fg-muted empty:hidden">{notice}</p>
          <Table stack aria-label={tl('title')}>
            <TableHeader>
              <TableRow>
                <TableHead>{tcol('name')}</TableHead><TableHead>{tcol('group')}</TableHead><TableHead>{tcol('enrolment')}</TableHead><TableHead>{tcol('required')}</TableHead>
                <TableHead>{tcol('attendance')}</TableHead><TableHead>{tcol('grade')}</TableHead><TableHead>{tcol('endorsement')}</TableHead>
                <TableHead>{tcol('participation')}</TableHead><TableHead>{tcol('approval')}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {rows.map((r) => (
                <TableRow key={r.userId} selected={picked.has(r.userId)}>
                  <TableCell primary>
                    <div className="flex items-center gap-4">
                      <Checkbox id={`cert-row-${r.userId}`} checked={picked.has(r.userId)} onCheckedChange={(on) => toggle(r.userId, on)} label={<span className="sr-only">{tl('selectRow', { name: r.displayName })}</span>} />
                      <span className="font-medium text-fg-primary">{r.displayName}</span>
                    </div>
                  </TableCell>
                  <TableCell label={tcol('group')}>{r.groups.length > 0 ? r.groups.map((g) => g.name).join(', ') : t('noGroup')}</TableCell>
                  <TableCell label={tcol('enrolment')}>{enrolment(r.enrolmentStatus)}</TableCell>
                  <TableCell label={tcol('required')}>{r.requiredDone}/{r.requiredTotal}</TableCell>
                  <TableCell label={tcol('attendance')}>{r.attendance.held === 0 ? '—' : `${r.attendance.attended}/${r.attendance.held} (${percent(r.attendance.percent)})`}</TableCell>
                  <TableCell label={tcol('grade')}>{percent(r.grade?.percent)}</TableCell>
                  <TableCell label={tcol('endorsement')}>
                    {r.endorsed ? <>{t('endorsed.yes')}{r.endorsedBy ? <span className="block text-xs text-fg-muted">{t('endorsed.by', { name: r.endorsedBy })}</span> : null}</> : t('endorsed.no')}
                  </TableCell>
                  <TableCell label={tcol('participation')}><OutcomeBadge outcome={r.participation} /></TableCell>
                  <TableCell label={tcol('approval')}><OutcomeBadge outcome={r.approval} /></TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </>
      )}
    </div>
  );
}
