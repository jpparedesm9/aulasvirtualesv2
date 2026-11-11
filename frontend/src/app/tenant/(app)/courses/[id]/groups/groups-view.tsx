'use client';
import { useQueries } from '@tanstack/react-query';
import { Pencil, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Alert, Button, EmptyState, IconButton, RadioGroup, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { apiFetch } from '@/lib/api/client';
import { useApiQuery } from '@/lib/api/hooks';
import type { CourseDto, CourseRole, GroupMode, PageResponse, ParticipantDto } from '@/lib/api/types';
import { groupErrorMessage } from '@/lib/groups/errors';
import { groupsKey, useGroupAccess, useGroups, useSetGroupMode } from '@/lib/groups/hooks';
import type { GroupDto } from '@/lib/groups/types';
import { GroupMembers } from './group-members';
import { LazyDeleteGroupDialog, LazyGroupDialog } from './lazy';

const MODES: GroupMode[] = ['NONE', 'VISIBLE', 'SEPARATE'];
const TEACHING = ['EDITING_TEACHER', 'TEACHER'];

/**
 * Los docentes matriculados que no están en ningún paralelo. En modo «Separados» ven todos los paralelos hasta que se les asigna uno.
 * Se pide por cada rol docente (el servidor topa la página en 200 y ordena por nombre: sin filtro, los docentes de un curso grande quedarían fuera).
 * `more` cuenta a los que la respuesta declara y no trae.
 */
function useUnassignedTeachers(courseId: string, enabled: boolean): { names: string[]; more: number } {
  const { data: roles } = useApiQuery<CourseRole[]>(['course-roles'], 'tenant/course-roles', { enabled });
  const codes = (roles ?? []).filter((r) => TEACHING.includes(r.archetype)).map((r) => r.code);
  const pages = useQueries({
    queries: codes.map((code) => ({
      queryKey: [...groupsKey(courseId), 'unassigned', code],
      queryFn: () => apiFetch<PageResponse<ParticipantDto>>(`tenant/courses/${encodeURIComponent(courseId)}/participants?group=none&role=${encodeURIComponent(code)}&size=200`),
      enabled,
    })),
  });
  const names = new Map<string, string>();
  let more = 0;
  for (const { data } of pages) {
    if (!data) continue;
    for (const p of data.content) names.set(p.user.id, p.user.displayName);
    more += Math.max(0, data.totalElements - data.content.length);
  }
  return { names: [...names.values()], more };
}

/**
 * Pantalla de paralelos del curso: modo, lista y miembros. Con `canManage` aparecen los controles de escritura; sin él es de solo lectura.
 * `GroupAccess.canManage` no baja con el periodo cerrado: un curso de solo lectura (`course.readOnly`) quita los controles y pinta el aviso.
 */
export function GroupsView({ courseId, course: initial }: { courseId: string; course: CourseDto }) {
  const t = useTranslations('groups');
  const te = useTranslations('groups.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const { data: course = initial } = useApiQuery<CourseDto>(['course', courseId], `tenant/courses/${courseId}`, { initialData: initial });
  const { data: access } = useGroupAccess(courseId);
  const canManage = (access?.canManage ?? false) && !course.readOnly;
  const restricted = access?.restricted ?? false;
  const { data: groups, isPending, isError, refetch } = useGroups(courseId);
  const setMode = useSetGroupMode(courseId);
  const { names: unassigned, more: unassignedMore } = useUnassignedTeachers(courseId, course.groupMode === 'SEPARATE' && access !== undefined && !restricted);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [editing, setEditing] = useState<{ group: GroupDto | null } | null>(null);
  const [deleting, setDeleting] = useState<string | null>(null);
  // Tras borrar, la fila que abrió el diálogo ya no existe: el foco pasa al encabezado de la lista (WCAG 2.4.3).
  const [refocus, setRefocus] = useState(0);
  const listHeading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { if (refocus > 0) listHeading.current?.focus(); }, [refocus]);
  // Aviso que se lee sin mover el foco: el RadioGroup sigue habilitado mientras guarda.
  const [modeStatus, setModeStatus] = useState<'saving' | 'saved' | null>(null);
  const selected = (groups ?? []).find((g) => g.id === selectedId) ?? null;

  const changeMode = (mode: string) => {
    if (setMode.isPending) return;
    setModeStatus('saving');
    setMode.mutate(mode as GroupMode, {
      onSuccess: () => setModeStatus('saved'),
      onError: (e) => { setModeStatus(null); toast({ title: groupErrorMessage(e, te, te('generic')), tone: 'danger' }); },
    });
  };
  const create = canManage ? <Button onClick={() => setEditing({ group: null })}>{t('create')}</Button> : null;

  return (
    <div className="grid gap-9">
      <PageHeader title={t('title')} description={course.fullName} actions={groups && groups.length > 0 ? create : null} />

      {course.readOnly ? <ReadOnlyNotice /> : null}
      {restricted ? <Alert tone="info">{t('restricted')}</Alert> : null}

      <section aria-labelledby="grp-mode-title" className="grid gap-5">
        <h2 id="grp-mode-title" className="text-lg font-semibold tracking-tight text-fg-primary">{t('mode.label')}</h2>
        {canManage
          ? <RadioGroup aria-labelledby="grp-mode-title" value={course.groupMode} onValueChange={changeMode} options={MODES.map((m) => ({ value: m, label: t(`mode.${m}`) }))} />
          : <p className="text-sm text-fg-default">{t(`mode.${course.groupMode}`)}</p>}
        <p role="status" className="text-sm text-fg-muted empty:hidden">{modeStatus === 'saving' ? t('modeSaving') : modeStatus === 'saved' ? t('modeSaved') : null}</p>
        {unassigned.length > 0 ? <Alert tone="warning" title={t('unassignedTitle')}>{t('unassignedBody', { names: unassignedMore > 0 ? `${unassigned.join(', ')} ${t('andMore', { count: unassignedMore })}` : unassigned.join(', ') })}</Alert> : null}
      </section>

      <section aria-labelledby="grp-list-title" className="grid gap-5">
        <h2 id="grp-list-title" ref={listHeading} tabIndex={-1} className="text-lg font-semibold tracking-tight text-fg-primary">{t('listTitle')}</h2>
        {isPending ? <Skeleton className="h-32" /> : isError ? (
          <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => refetch()}>{tc('retry')}</Button>}>{t('listError')}</Alert>
        ) : groups && groups.length === 0 ? (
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
                        <IconButton label={`${t('delete')}: ${g.name}`} variant="ghost" size="sm" onClick={() => setDeleting(g.id)}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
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
      {canManage && deleting ? <LazyDeleteGroupDialog courseId={courseId} groupId={deleting} onClose={(deleted) => { setDeleting(null); if (deleted) setRefocus((n) => n + 1); }} onDeleted={(id) => setSelectedId((cur) => (cur === id ? null : cur))} /> : null}
    </div>
  );
}
