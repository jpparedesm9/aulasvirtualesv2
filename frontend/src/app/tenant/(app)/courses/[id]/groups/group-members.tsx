'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Avatar, Badge, Button, Skeleton, useToast } from '@/components/ui';
import { groupErrorMessage } from '@/lib/groups/errors';
import { useGroupMembers, useRemoveGroupMember } from '@/lib/groups/hooks';
import type { GroupDto, GroupMemberDto } from '@/lib/groups/types';
import { LazyAddMembersDialog } from './lazy';

/** Los miembros de un paralelo en dos listas. Los que puso un método de matrícula no se quitan aquí y se dice de dónde vienen. */
export function GroupMembers({ courseId, group, canManage }: { courseId: string; group: GroupDto; canManage: boolean }) {
  const t = useTranslations('groups');
  const te = useTranslations('groups.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const { data: members, isPending, isError, refetch } = useGroupMembers(courseId, group.id);
  const remove = useRemoveGroupMember(courseId);
  const [adding, setAdding] = useState(false);
  const teachers = (members ?? []).filter((m) => m.teaching);
  const students = (members ?? []).filter((m) => !m.teaching);

  const quit = async (m: GroupMemberDto) => {
    try { await remove.mutateAsync({ groupId: group.id, userId: m.user.id }); toast({ title: t('removed'), tone: 'success' }); }
    catch (e) { toast({ title: groupErrorMessage(e, te, te('generic')), tone: 'danger' }); }
  };
  const list = (label: string, items: GroupMemberDto[], empty: string) => (
    <section className="grid content-start gap-4">
      <h3 className="text-sm font-semibold text-fg-primary">{label}</h3>
      {items.length === 0 ? <p className="text-sm text-fg-muted">{empty}</p> : (
        <ul className="grid gap-3" aria-label={label}>
          {items.map((m) => (
            <li key={m.user.id} className="flex flex-wrap items-center justify-between gap-x-5 gap-y-2">
              <span className="flex min-w-0 items-center gap-4">
                <Avatar name={m.user.displayName} size="sm" seed={m.user.id} />
                <span className="grid min-w-0"><span className="truncate font-medium text-fg-primary">{m.user.displayName}</span><span className="truncate text-xs text-fg-muted">{m.user.email}</span></span>
              </span>
              {m.source === 'ENROL' ? (
                <span className="grid justify-items-end gap-1 text-right"><Badge tone="neutral">{t('byEnrolment')}</Badge><span className="text-xs text-fg-muted">{t('sourceEnrol')}</span></span>
              ) : canManage ? (
                <Button variant="ghost" size="sm" aria-label={`${t('remove')}: ${m.user.displayName}`} onClick={() => quit(m)}>{t('remove')}</Button>
              ) : null}
            </li>
          ))}
        </ul>
      )}
    </section>
  );

  return (
    <section aria-labelledby="grp-members-title" className="grid gap-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h2 id="grp-members-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('membersTitle', { name: group.name })}</h2>
        {canManage ? <Button onClick={() => setAdding(true)}>{t('add')}</Button> : null}
      </div>
      {isPending ? <Skeleton className="h-24" /> : isError ? (
        <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => refetch()}>{tc('retry')}</Button>}>{t('membersError')}</Alert>
      ) : (
        <div className="grid gap-7 md:grid-cols-2">
          {list(t('teachers'), teachers, t('noTeachers'))}
          {list(t('students'), students, t('noStudents'))}
        </div>
      )}
      {canManage && adding ? <LazyAddMembersDialog courseId={courseId} group={group} onClose={() => setAdding(false)} /> : null}
    </section>
  );
}
