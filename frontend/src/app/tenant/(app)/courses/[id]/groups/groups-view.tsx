'use client';
import { Pencil, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { Alert, Button, EmptyState, IconButton, RadioGroup, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { useApiQuery } from '@/lib/api/hooks';
import type { CourseDto, CourseRole, GroupMode, PageResponse, ParticipantDto } from '@/lib/api/types';
import { groupErrorMessage } from '@/lib/groups/errors';
import { groupsKey, useGroupAccess, useGroups, useSetGroupMode } from '@/lib/groups/hooks';
import type { GroupDto } from '@/lib/groups/types';
import { GroupMembers } from './group-members';
import { LazyDeleteGroupDialog, LazyGroupDialog } from './lazy';

const MODES: GroupMode[] = ['NONE', 'VISIBLE', 'SEPARATE'];
const TEACHING = ['EDITING_TEACHER', 'TEACHER'];

/** Los docentes matriculados que no están en ningún paralelo. En modo «Separados» ven todos los paralelos hasta que se les asigna uno. */
function useUnassignedTeachers(courseId: string, enabled: boolean): string[] {
  const { data: roles } = useApiQuery<CourseRole[]>(['course-roles'], 'tenant/course-roles', { enabled });
  const { data } = useApiQuery<PageResponse<ParticipantDto>>([...groupsKey(courseId), 'unassigned'], `tenant/courses/${courseId}/participants?group=none&size=200`, { enabled });
  const teaching = new Set((roles ?? []).filter((r) => TEACHING.includes(r.archetype)).map((r) => r.code));
  const names = new Map<string, string>();
  for (const p of data?.content ?? []) if (teaching.has(p.roleCode)) names.set(p.user.id, p.user.displayName);
  return [...names.values()];
}

/** Pantalla de paralelos del curso: modo, lista y miembros. Con `canManage` aparecen los controles de escritura; sin él es de solo lectura. */
export function GroupsView({ courseId, course: initial }: { courseId: string; course: CourseDto }) {
  const t = useTranslations('groups');
  const te = useTranslations('groups.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const { data: course = initial } = useApiQuery<CourseDto>(['course', courseId], `tenant/courses/${courseId}`, { initialData: initial });
  const { data: access } = useGroupAccess(courseId);
  const canManage = access?.canManage ?? false;
  const restricted = access?.restricted ?? false;
  const { data: groups, isPending } = useGroups(courseId);
  const setMode = useSetGroupMode(courseId);
  const unassigned = useUnassignedTeachers(courseId, course.groupMode === 'SEPARATE' && access !== undefined && !restricted);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [editing, setEditing] = useState<{ group: GroupDto | null } | null>(null);
  const [deleting, setDeleting] = useState<GroupDto | null>(null);
  const selected = (groups ?? []).find((g) => g.id === selectedId) ?? null;

  const changeMode = (mode: string) => setMode.mutate(mode as GroupMode, {
    onSuccess: () => toast({ title: t('modeSaved'), tone: 'success' }),
    onError: (e) => toast({ title: groupErrorMessage(e, te, te('generic')), tone: 'danger' }),
  });
  const create = canManage ? <Button onClick={() => setEditing({ group: null })}>{t('create')}</Button> : null;

  return (
    <div className="grid gap-9">
      <PageHeader title={t('title')} description={course.fullName} actions={groups && groups.length > 0 ? create : null} />

      {restricted ? <Alert tone="info">{t('restricted')}</Alert> : null}

      <section aria-labelledby="grp-mode-title" className="grid gap-5">
        <h2 id="grp-mode-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('mode.label')}</h2>
        {canManage
          ? <RadioGroup aria-labelledby="grp-mode-title" value={course.groupMode} onValueChange={changeMode} options={MODES.map((m) => ({ value: m, label: t(`mode.${m}`), disabled: setMode.isPending }))} />
          : <p className="text-sm text-fg-default">{t(`mode.${course.groupMode}`)}</p>}
        {unassigned.length > 0 ? <Alert tone="warning" title={t('unassignedTitle')}>{t('unassignedBody', { names: unassigned.join(', ') })}</Alert> : null}
      </section>

      <section aria-labelledby="grp-list-title" className="grid gap-5">
        <h2 id="grp-list-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('listTitle')}</h2>
        {isPending ? <Skeleton className="h-32" /> : groups && groups.length === 0 ? (
          <EmptyState title={t('empty')} description={canManage ? t('emptyBody') : undefined} action={create} />
        ) : (
          <Table stack aria-labelledby="grp-list-title">
            <TableHeader>
              <TableRow>
                <TableHead>{t('name')}</TableHead><TableHead>{t('idNumber')}</TableHead><TableHead>{t('students')}</TableHead><TableHead>{t('teachers')}</TableHead>
                {canManage ? <TableHead><span className="sr-only">{tc('actions')}</span></TableHead> : null}
              </TableRow>
            </TableHeader>
            <TableBody>
              {(groups ?? []).map((g) => (
                <TableRow key={g.id} selected={g.id === selectedId}>
                  <TableCell primary>
                    <button type="button" aria-pressed={g.id === selectedId} onClick={() => setSelectedId(g.id === selectedId ? null : g.id)} className="rounded-sm text-left font-medium text-fg-link hover:underline focus-visible:focus-ring">{g.name}</button>
                  </TableCell>
                  <TableCell label={t('idNumber')} className="text-fg-muted">{g.idNumber ?? '—'}</TableCell>
                  <TableCell label={t('students')}>{g.students}</TableCell>
                  <TableCell label={t('teachers')}>{g.teachers}</TableCell>
                  {canManage ? (
                    <TableCell>
                      <div className="flex justify-end gap-2">
                        <IconButton label={`${t('edit')}: ${g.name}`} variant="ghost" size="sm" onClick={() => setEditing({ group: g })}><Pencil className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                        <IconButton label={`${t('delete')}: ${g.name}`} variant="ghost" size="sm" onClick={() => setDeleting(g)}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                      </div>
                    </TableCell>
                  ) : null}
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </section>

      {selected ? <GroupMembers courseId={courseId} group={selected} canManage={canManage} /> : null}

      {canManage && editing ? <LazyGroupDialog courseId={courseId} group={editing.group} onClose={() => setEditing(null)} /> : null}
      {canManage && deleting ? <LazyDeleteGroupDialog courseId={courseId} group={deleting} onClose={() => setDeleting(null)} onDeleted={(id) => setSelectedId((cur) => (cur === id ? null : cur))} /> : null}
    </div>
  );
}
