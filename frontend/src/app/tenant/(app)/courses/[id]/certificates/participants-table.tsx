'use client';
import { useTranslations } from 'next-intl';
import { useMemo, useState } from 'react';
import { Alert, Badge, Button, Checkbox, EmptyState, Field, Select, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { issuedPdfHref } from '@/lib/certificates/admin-api';
import { downloadParticipantsCsv } from '@/lib/certificates/csv';
import { certificateErrorMessage } from '@/lib/certificates/errors';
import { useCertificateParticipants, useCreateOrders, useEndorse, useRegenerateCertificate } from '@/lib/certificates/hooks';
import type { CertificateKind, IssuedRef, Outcome, ParticipantRow, StateFilter } from '@/lib/certificates/types';
import { GroupFilter } from '../group-filter';
import { RevokeDialog } from '../../../admin/certificates/revoke-dialog';
import { BulkProgress } from './bulk-progress';
import { IssueDialog } from './issue-dialog';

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

const KINDS: ReadonlyArray<{ kind: CertificateKind; outcome: 'participation' | 'approval'; cert: 'participationCertificate' | 'approvalCertificate' }> = [
  { kind: 'PARTICIPATION', outcome: 'participation', cert: 'participationCertificate' },
  { kind: 'APPROVAL', outcome: 'approval', cert: 'approvalCertificate' },
];
const isValid = (c: IssuedRef | null): c is IssuedRef => c?.status === 'VALID';
/** Tipos que se pueden emitir a mano a esta persona: los activos del curso para los que no tiene uno vigente. */
const issuable = (r: ParticipantRow) => KINDS.filter((k) => r[k.outcome] !== 'NOT_ENABLED' && !isValid(r[k.cert])).map((k) => ({ type: k.kind, outcome: r[k.outcome] }));
const hasValid = (r: ParticipantRow) => KINDS.some((k) => isValid(r[k.cert]));
/** Quien cumple un tipo activo y no tiene ningún certificado de ese tipo (ni vigente ni revocado): a quien alcanza «Emitir a todos los que cumplen», pues el trabajo omite a quien ya tuvo uno. */
const awaitsIssue = (r: ParticipantRow) => KINDS.some((k) => r[k.outcome] === 'QUALIFIED' && r[k.cert] === null);

/** Lo emitido de un tipo con sus acciones, o el estado frente a los requisitos si aún no hay nada emitido. */
function CertificateCell({ row, kind, canManage, busy, onRegenerate, onRevoke }: {
  row: ParticipantRow; kind: (typeof KINDS)[number]; canManage: boolean; busy: boolean; onRegenerate: (c: IssuedRef) => void; onRevoke: (c: IssuedRef) => void;
}) {
  const t = useTranslations('certificates.row');
  const cert = row[kind.cert];
  if (!cert) return <OutcomeBadge outcome={row[kind.outcome]} />;
  const valid = isValid(cert);
  return (
    <div className="grid justify-items-start gap-2">
      {valid ? <Badge tone="success" dot>{t('issued', { code: cert.code })}</Badge> : <Badge tone="danger" dot>{t('revoked')}</Badge>}
      <div className="flex flex-wrap gap-x-4 gap-y-1">
        <a className="text-sm text-accent underline-offset-2 hover:underline" href={issuedPdfHref(cert.id)} target="_blank" rel="noopener noreferrer" aria-label={t('viewPdfOf', { code: cert.code })}>{t('viewPdf')}</a>
        {valid ? <Button variant="ghost" size="sm" disabled={busy} aria-label={t('regenerateOf', { code: cert.code })} onClick={() => onRegenerate(cert)}>{t('regenerate')}</Button> : null}
        {valid && canManage ? <Button variant="ghost" size="sm" aria-label={t('revokeOf', { code: cert.code })} onClick={() => onRevoke(cert)}>{t('revoke')}</Button> : null}
      </div>
    </div>
  );
}

/**
 * Lista de estudiantes con su estado, visto bueno en bloque sobre la selección, exportación a CSV y la emisión: lo emitido en cada tipo, emitir
 * a mano, regenerar, ver el PDF, revocar (solo con `canManage`) y las órdenes en bloque con su avance.
 */
export function ParticipantsTable({ courseId, courseName, canManage }: { courseId: string; courseName: string; canManage: boolean }) {
  const t = useTranslations('certificates');
  const tl = useTranslations('certificates.list');
  const tcol = useTranslations('certificates.col');
  const te = useTranslations('certificates.errors');
  const tr = useTranslations('certificates.row');
  const tc = useTranslations('common');
  const [group, setGroup] = useState<string | null>(null);
  const [state, setState] = useState<StateFilter>('all');
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [notice, setNotice] = useState<string | null>(null);
  const [issueFor, setIssueFor] = useState<ParticipantRow | null>(null);
  const [revokeFor, setRevokeFor] = useState<IssuedRef | null>(null);
  const [orderIds, setOrderIds] = useState<string[]>([]);
  const { toast } = useToast();
  const { data, isPending, isError, refetch } = useCertificateParticipants(courseId, { group, state });
  const endorse = useEndorse(courseId);
  const regenerate = useRegenerateCertificate(courseId);
  const orders = useCreateOrders(courseId);
  const rows = useMemo(() => data?.rows ?? [], [data]);
  // Solo cuenta lo que se ve: al filtrar, lo marcado que ya no está en la lista no se envía.
  const selected = rows.filter((r) => picked.has(r.userId)).map((r) => r.userId);
  const all = rows.length > 0 && selected.length === rows.length;
  const qualifiedIds = rows.filter(awaitsIssue).map((r) => r.userId);
  const selectedWithCertificate = rows.filter((r) => picked.has(r.userId) && hasValid(r)).map((r) => r.userId);
  const order = (kind: 'ISSUE_QUALIFIED' | 'REGENERATE', userIds: string[]) => {
    setNotice(null);
    setOrderIds([]);
    orders.mutate({ kind, userIds }, { onSuccess: setOrderIds });
  };
  const doRegenerate = (c: IssuedRef) => {
    setNotice(null);
    regenerate.mutate(c.id, { onSuccess: () => toast({ title: tr('regenerated', { code: c.code }), tone: 'success' }) });
  };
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

      <p role="status" className="text-sm text-fg-muted empty:hidden">{notice}</p>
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
          <div className="flex flex-wrap items-center gap-5">
            <Button size="sm" disabled={qualifiedIds.length === 0 || orders.isPending} onClick={() => order('ISSUE_QUALIFIED', qualifiedIds)}>{tr('issueAll', { count: qualifiedIds.length })}</Button>
            <Button size="sm" variant="secondary" disabled={selectedWithCertificate.length === 0 || orders.isPending} onClick={() => order('REGENERATE', selectedWithCertificate)}>{tr('regenerateSelected')}</Button>
          </div>
          <BulkProgress courseId={courseId} orderIds={orderIds} />
          {regenerate.isError ? <Alert tone="danger">{certificateErrorMessage(regenerate.error, te, te('generic'))}</Alert> : null}
          {orders.isError ? <Alert tone="danger">{certificateErrorMessage(orders.error, te, te('generic'))}</Alert> : null}
          {endorse.isError ? <Alert tone="danger">{certificateErrorMessage(endorse.error, te, te('generic'))}</Alert> : null}
          <Table stack aria-label={tl('title')}>
            <TableHeader>
              <TableRow>
                <TableHead>{tcol('name')}</TableHead><TableHead>{tcol('group')}</TableHead><TableHead>{tcol('enrolment')}</TableHead><TableHead>{tcol('required')}</TableHead>
                <TableHead>{tcol('attendance')}</TableHead><TableHead>{tcol('grade')}</TableHead><TableHead>{tcol('endorsement')}</TableHead>
                <TableHead>{tcol('participation')}</TableHead><TableHead>{tcol('approval')}</TableHead><TableHead>{tcol('actions')}</TableHead>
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
                  {KINDS.map((k) => (
                    <TableCell key={k.kind} label={tcol(k.outcome)}>
                      <CertificateCell row={r} kind={k} canManage={canManage} busy={regenerate.isPending} onRegenerate={doRegenerate} onRevoke={setRevokeFor} />
                    </TableCell>
                  ))}
                  <TableCell label={tcol('actions')}>
                    {issuable(r).length > 0
                      ? <Button variant="secondary" size="sm" aria-label={tr('issueByHandTo', { name: r.displayName })} onClick={() => setIssueFor(r)}>{tr('issueByHand')}</Button>
                      : <span aria-hidden className="text-fg-muted">—</span>}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </>
      )}
      {issueFor ? <IssueDialog courseId={courseId} userId={issueFor.userId} name={issueFor.displayName} options={issuable(issueFor)} onClose={() => setIssueFor(null)} /> : null}
      {revokeFor ? <RevokeDialog item={revokeFor} onClose={() => setRevokeFor(null)} /> : null}
    </div>
  );
}
