'use client';
import { useQueryClient } from '@tanstack/react-query';
import { Pencil, Trash2 } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Avatar, AlertDialog, AlertDialogContent, Badge, Button, EmptyState, IconButton, Input, Pagination, Select, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { api, useApiQuery } from '@/lib/api/hooks';
import { enrolErrorMessage } from '@/lib/api/enrol-errors';
import type { CourseRole, PageResponse, ParticipantDto } from '@/lib/api/types';
import { useGroupAccess, useGroups } from '@/lib/groups/hooks';
import { LazyEditEnrollmentDialog, LazyEnrolDialog, LazyImportDialog } from './lazy';

const SIZE = 50;
const ALL = '__all';

export function ParticipantsPanel({ courseId, canManage: mayManage }: { courseId: string; canManage: boolean }) {
  const t = useTranslations('enrol');
  const tc = useTranslations('common');
  const tg = useTranslations('groups');
  const te = useTranslations('errors');
  const f = useFormatter();
  const { toast } = useToast();
  const qc = useQueryClient();
  const [query, setQuery] = useState('');
  const [role, setRole] = useState(ALL);
  const [status, setStatus] = useState(ALL);
  const [group, setGroup] = useState(ALL);
  const [page, setPage] = useState(0);
  const [dialog, setDialog] = useState<null | 'enrol' | 'import'>(null);
  const [mounted, setMounted] = useState<Record<string, boolean>>({});
  const [editing, setEditing] = useState<ParticipantDto | null>(null);
  const [removing, setRemoving] = useState<ParticipantDto | null>(null);
  const q = query.trim();
  const path = `tenant/courses/${courseId}/participants?page=${page}&size=${SIZE}${q ? `&query=${encodeURIComponent(q)}` : ''}${role !== ALL ? `&role=${role}` : ''}${status !== ALL ? `&status=${status}` : ''}${group !== ALL ? `&group=${group}` : ''}`;
  const { data, isPending, isError } = useApiQuery<PageResponse<ParticipantDto>>(['participants', courseId, page, q, role, status, group], path);
  const ids = (data?.content ?? []).map((p) => p.user.id);
  const { data: progress } = useApiQuery<Array<{ userId: string; percent: number }>>(
    ['progress-participants', courseId, ids.join(',')],
    `tenant/courses/${courseId}/progress/participants?userIds=${ids.join(',')}`,
    { enabled: ids.length > 0 && ids.length <= 100, staleTime: 30_000 });
  const percentOf = (userId: string) => progress?.find((r) => r.userId === userId)?.percent;
  const { data: groups = [], isPending: groupsPending } = useGroups(courseId);
  const hasGroups = groups.length > 0;
  // Restringida a sus paralelos: no matricula, edita, da de baja ni importa (el servidor responde 403). Solo se pregunta si hay paralelos;
  // hasta saber si los hay (y, si los hay, si quien mira está restringida) no se ofrecen las acciones.
  const { data: access } = useGroupAccess(courseId, { enabled: mayManage && hasGroups });
  const restricted = hasGroups && access?.restricted === true;
  const canManage = mayManage && !groupsPending && (!hasGroups || access?.restricted === false);
  const { data: roles = [] } = useApiQuery<CourseRole[]>(['course-roles'], 'tenant/course-roles');
  const roleName = (code: string) => roles.find((r) => r.code === code)?.name ?? code;
  const date = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' }) : null);
  const invalidate = () => qc.invalidateQueries({ queryKey: ['participants', courseId] });
  const open = (d: 'enrol' | 'import') => { setMounted((m) => ({ ...m, [d]: true })); setDialog(d); };

  const remove = async () => {
    if (!removing) return;
    await api.delete(`tenant/courses/${courseId}/enrollments/${removing.enrollmentId}`);
    toast({ title: t('unenrolled'), tone: 'success' });
    setRemoving(null);
    await invalidate();
  };

  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-col gap-4 lg:flex-row lg:items-center lg:justify-between">
        <div className="flex flex-1 flex-col gap-4 sm:flex-row">
          <Input aria-label={t('searchUsers')} placeholder={t('searchUsers')} value={query} onChange={(e) => { setQuery(e.target.value); setPage(0); }} className="sm:max-w-xs" />
          <Select aria-label={t('role')} value={role} onValueChange={(v) => { setRole(v); setPage(0); }} className="sm:max-w-[12rem]"
            options={[{ value: ALL, label: t('allRoles') }, ...roles.map((r) => ({ value: r.code, label: r.name }))]} />
          <Select aria-label={t('status')} value={status} onValueChange={(v) => { setStatus(v); setPage(0); }} className="sm:max-w-[12rem]"
            options={[{ value: ALL, label: t('allStatuses') }, { value: 'ACTIVE', label: t('statusACTIVE') }, { value: 'SUSPENDED', label: t('statusSUSPENDED') }]} />
          {hasGroups ? (
            <Select aria-label={tg('group')} value={group} onValueChange={(v) => { setGroup(v); setPage(0); }} className="sm:max-w-[12rem]"
              options={[{ value: ALL, label: tg('allGroups') }, ...groups.map((g) => ({ value: g.id, label: g.name })), { value: 'none', label: tg('noGroup') }]} />
          ) : null}
        </div>
        {canManage ? (
          <div className="flex gap-4">
            <Button variant="secondary" onClick={() => open('import')}>{t('import')}</Button>
            <Button onClick={() => open('enrol')}>{t('enrolUsers')}</Button>
          </div>
        ) : null}
      </div>

      {restricted ? <Alert tone="info">{tg('restricted')}</Alert> : null}
      {isError ? null : isPending ? null : data && data.content.length === 0 ? (
        <EmptyState title={t('participantsEmpty')} description={t('participantsEmptyBody')} />
      ) : (
        <Table stack>
          <TableHeader>
            <TableRow>
              <TableHead>{t('user')}</TableHead><TableHead>{t('role')}</TableHead><TableHead>{t('method')}</TableHead><TableHead>{t('status')}</TableHead><TableHead>{t('period')}</TableHead><TableHead>{t('progress')}</TableHead>{hasGroups ? <TableHead>{tg('group')}</TableHead> : null}
              {canManage ? <TableHead><span className="sr-only">{tc('actions')}</span></TableHead> : null}
            </TableRow>
          </TableHeader>
          <TableBody>
            {(data?.content ?? []).map((p) => (
              <TableRow key={p.enrollmentId}>
                <TableCell primary>
                  <div className="flex items-center gap-5">
                    <Avatar name={p.user.displayName} size="sm" seed={p.user.id} />
                    <div className="grid"><span className="font-medium">{p.user.displayName}</span><span className="text-xs text-fg-muted">{p.user.email}</span></div>
                  </div>
                </TableCell>
                <TableCell label={t('role')}>{roleName(p.roleCode)}</TableCell>
                <TableCell label={t('method')}>
                  {p.methodType ? t(`method${p.methodType}`) : '—'}
                  {p.methodType === 'MEMBERSHIP' ? <span className="mt-1 block text-xs text-fg-muted">{t('protectedMembershipHint')}</span> : null}
                </TableCell>
                <TableCell label={t('status')}>
                  {p.status === 'SUSPENDED' ? <Badge tone="warning" dot>{t('statusSUSPENDED')}</Badge>
                    : p.effective ? <Badge tone="success" dot>{t('statusACTIVE')}</Badge> : <Badge tone="neutral" dot>{t('notCurrent')}</Badge>}
                </TableCell>
                <TableCell label={t('period')} className="text-xs text-fg-muted">{p.startsAt || p.endsAt ? `${date(p.startsAt) ?? '…'} → ${date(p.endsAt) ?? '…'}` : t('noLimit')}</TableCell>
                <TableCell label={t('progress')} className="text-xs text-fg-muted">{percentOf(p.user.id) !== undefined ? `${percentOf(p.user.id)} %` : '—'}</TableCell>
                {hasGroups ? (
                  <TableCell label={tg('group')}>
                    {p.groups.length > 0 ? p.groups.map((g) => g.name).join(', ') : <><span aria-hidden>—</span><span className="sr-only">{tg('noGroup')}</span></>}
                  </TableCell>
                ) : null}
                {canManage ? (
                  <TableCell>
                    <div className="flex justify-end gap-2">
                      {p.methodType !== 'MEMBERSHIP' ? (
                        <IconButton label={`${t('edit')}: ${p.user.displayName}`} variant="ghost" size="sm" onClick={() => setEditing(p)}><Pencil className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                      ) : null}
                      {p.methodType !== 'COHORT' && p.methodType !== 'MEMBERSHIP' ? (
                        <IconButton label={`${t('unenrol')}: ${p.user.displayName}`} variant="ghost" size="sm" onClick={() => setRemoving(p)}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                      ) : null}
                    </div>
                  </TableCell>
                ) : null}
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {data && data.totalElements > data.size ? (
        <Pagination page={data.page} size={data.size} total={data.totalElements} onPageChange={setPage}
          labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
      ) : null}

      {canManage && mounted.enrol ? <LazyEnrolDialog courseId={courseId} roles={roles} groups={groups} open={dialog === 'enrol'} onOpenChange={(o) => setDialog(o ? 'enrol' : null)} onDone={invalidate} /> : null}
      {canManage && mounted.import ? <LazyImportDialog courseId={courseId} hasGroups={hasGroups} open={dialog === 'import'} onOpenChange={(o) => setDialog(o ? 'import' : null)} onDone={invalidate} /> : null}
      {canManage && editing ? <LazyEditEnrollmentDialog courseId={courseId} participant={editing} roles={roles} groups={groups} open onOpenChange={(o) => { if (!o) setEditing(null); }} onDone={invalidate} /> : null}
      <AlertDialog open={removing !== null} onOpenChange={(o) => { if (!o) setRemoving(null); }}>
        {removing ? (
          <AlertDialogContent title={t('unenrolConfirm', { name: removing.user.displayName })} description={t('unenrolBody')} confirmLabel={t('unenrol')} cancelLabel={tc('cancel')} tone="danger"
            onConfirm={remove} onError={(e) => toast({ title: enrolErrorMessage(e, t, te('generic')), tone: 'danger' })} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
