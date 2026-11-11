'use client';
import { useQueryClient } from '@tanstack/react-query';
import { Trash2 } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { AlertDialog, AlertDialogContent, Avatar, Breadcrumbs, Button, IconButton, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { api, useApiQuery } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { CohortDto, CohortMember } from '@/lib/api/types';
import { LazyAddMembersDialog, LazyCohortDialog } from '../lazy';

export function CohortDetail({ initial, initialMembers, canManage }: { initial: CohortDto; initialMembers: CohortMember[]; canManage: boolean }) {
  const t = useTranslations('cohorts');
  const tc = useTranslations('common');
  const tn = useTranslations('nav');
  const te = useTranslations('errors');
  const f = useFormatter();
  const { toast } = useToast();
  const qc = useQueryClient();
  const router = useRouter();
  const navigate = useNavigate();
  const { data: cohort = initial } = useApiQuery<CohortDto>(['cohort', initial.id], `tenant/cohorts/${initial.id}`, { initialData: initial });
  const { data: members = initialMembers } = useApiQuery<CohortMember[]>(['cohort-members', initial.id], `tenant/cohorts/${initial.id}/members`, { initialData: initialMembers });
  const [dialog, setDialog] = useState<null | 'add' | 'edit'>(null);
  const [mounted, setMounted] = useState<Record<string, boolean>>({});
  const [removing, setRemoving] = useState<CohortMember | null>(null);
  const [deleting, setDeleting] = useState(false);
  const refresh = () => Promise.all([qc.invalidateQueries({ queryKey: ['cohort-members', initial.id] }), qc.invalidateQueries({ queryKey: ['cohort', initial.id] }), qc.invalidateQueries({ queryKey: ['cohorts'] })]).then(() => router.refresh());
  const open = (d: 'add' | 'edit') => { setMounted((m) => ({ ...m, [d]: true })); setDialog(d); };

  const removeMember = async () => {
    if (!removing) return;
    await api.delete(`tenant/cohorts/${cohort.id}/members/${removing.userId}`);
    toast({ title: t('memberRemoved'), tone: 'success' });
    setRemoving(null);
    await refresh();
  };
  const deleteCohort = async () => {
    await api.delete(`tenant/cohorts/${cohort.id}`);
    await qc.invalidateQueries({ queryKey: ['cohorts'] });
    toast({ title: t('deleted'), tone: 'success' });
    navigate.replace('/admin/cohorts');
    router.refresh();
  };

  return (
    <>
      <PageHeader
        breadcrumbs={<Breadcrumbs ariaLabel={tc('breadcrumbs')} items={[{ label: tn('cohorts'), href: '/admin/cohorts' }, { label: cohort.name }]} />}
        title={cohort.name} description={cohort.description || (cohort.idNumber ?? undefined)}
        actions={canManage ? (
          <>
            <Button variant="secondary" onClick={() => open('edit')}>{tc('edit')}</Button>
            <Button variant="danger" onClick={() => setDeleting(true)}>{t('delete')}</Button>
            <Button onClick={() => open('add')}>{t('addMembers')}</Button>
          </>
        ) : null} />
      <Table stack>
        <TableHeader>
          <TableRow><TableHead>{t('name')}</TableHead><TableHead>{tn('users')}</TableHead><TableHead>{t('addedAt')}</TableHead>{canManage ? <TableHead><span className="sr-only">{tc('actions')}</span></TableHead> : null}</TableRow>
        </TableHeader>
        <TableBody>
          {members.length === 0 ? <TableEmpty colSpan={canManage ? 4 : 3}>{t('membersEmpty')}</TableEmpty> : members.map((m) => (
            <TableRow key={m.userId}>
              <TableCell primary className="font-medium"><span className="inline-flex items-center gap-5"><Avatar name={m.displayName} size="sm" seed={m.userId} />{m.displayName}</span></TableCell>
              <TableCell label={tn('users')}><span className="font-mono text-xs">{m.username}</span> <span className="text-xs text-fg-muted">{m.email}</span></TableCell>
              <TableCell label={t('addedAt')} className="text-xs text-fg-muted">{f.dateTime(new Date(m.addedAt), { dateStyle: 'medium' })}</TableCell>
              {canManage ? <TableCell><div className="flex justify-end"><IconButton label={`${t('removeMember')}: ${m.displayName}`} variant="ghost" size="sm" onClick={() => setRemoving(m)}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton></div></TableCell> : null}
            </TableRow>
          ))}
        </TableBody>
      </Table>
      {canManage && mounted.add ? <LazyAddMembersDialog cohortId={cohort.id} memberIds={members.map((m) => m.userId)} open={dialog === 'add'} onOpenChange={(o) => setDialog(o ? 'add' : null)} onDone={refresh} /> : null}
      {canManage && mounted.edit ? <LazyCohortDialog cohort={cohort} open={dialog === 'edit'} onOpenChange={(o) => setDialog(o ? 'edit' : null)} /> : null}
      <AlertDialog open={removing !== null} onOpenChange={(o) => { if (!o) setRemoving(null); }}>
        {removing ? <AlertDialogContent title={`${t('removeMember')}: ${removing.displayName}`} confirmLabel={t('removeMember')} cancelLabel={tc('cancel')} tone="danger" onConfirm={removeMember} onError={() => toast({ title: te('generic'), tone: 'danger' })} /> : null}
      </AlertDialog>
      <AlertDialog open={deleting} onOpenChange={setDeleting}>
        <AlertDialogContent title={t('deleteConfirm', { name: cohort.name })} description={t('deleteBody')} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger" onConfirm={deleteCohort}
          // Borrarla daría de baja a sus miembros de un curso cerrado: el servidor responde COURSE_READ_ONLY (decisión 9 del plan).
          onError={(e) => toast({ title: isApiError(e) && e.code === 'COURSE_READ_ONLY' ? t('deleteCourseReadOnly') : te('generic'), tone: 'danger' })} />
      </AlertDialog>
    </>
  );
}
