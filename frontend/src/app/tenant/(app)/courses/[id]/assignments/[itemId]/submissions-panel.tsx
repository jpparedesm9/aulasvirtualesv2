'use client';
import { ArrowLeft, Pencil } from 'lucide-react';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { AppLink } from '@/components/ui/app-link';
import { useFormatter, useTranslations } from 'next-intl';
import { useMemo, useRef, useState } from 'react';
import { Alert, Badge, Button, LoadMore, Sheet, SheetContent, Skeleton, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import { useAssignment, useSubmissions } from '@/lib/assignment/hooks';
import type { AssignmentDto, SubmissionFilter, SubmissionRowDto, SubmissionStatus } from '@/lib/assignment/types';
import { GroupFilter } from '../../group-filter';
import { AddAssignmentDialog } from '../../content/add-assignment-dialog';
import { GradePanel } from './grade-panel';

const FILTERS: readonly { key: 'all' | 'pending' | 'graded'; status: SubmissionFilter | null; label: 'filterAll' | 'filterPending' | 'filterGraded' }[] = [
  { key: 'all', status: null, label: 'filterAll' },
  { key: 'pending', status: 'pending', label: 'filterPending' },
  { key: 'graded', status: 'GRADED', label: 'filterGraded' },
];
const TONE: Record<SubmissionStatus, 'neutral' | 'accent' | 'warning' | 'success'> = { NOT_SUBMITTED: 'neutral', SUBMITTED: 'accent', LATE: 'warning', GRADED: 'success' };
/** Hay algo que calificar: el servidor responde 404 al detalle y a calificar de quien no entregó. */
const submitted = (r: SubmissionRowDto) => r.status !== 'NOT_SUBMITTED';
const pending = (r: SubmissionRowDto) => r.status === 'SUBMITTED' || r.status === 'LATE';

/**
 * Entregas de una tarea (solo docentes): estado de cada estudiante matriculado, filtro, paginación por cursor y panel lateral de
 * calificación. Los estudiantes sin entrega no se pueden abrir (no hay nada que ver ni calificar). En un curso de solo lectura (`readOnly`;
 * `canEdit` y `canGrade` no bajan) se ven las entregas y las notas, sin «Editar tarea» y con calificar y devolver desactivados.
 */
export function SubmissionsPanel({ courseId, courseTitle, assignment: initial }: { courseId: string; courseTitle: string; assignment: AssignmentDto }) {
  const t = useTranslations('assignment.submissions');
  const tGrade = useTranslations('assignment.grade');
  const format = useFormatter();
  const itemId = initial.itemId;
  // La tarea del servidor sirve de primer pintado; la consulta la mantiene al día (edición, pendientes por calificar).
  const live = useAssignment(courseId, itemId);
  const assignment = live.data ?? initial;
  const canEdit = assignment.canEdit && !assignment.readOnly;
  const [filterKey, setFilterKey] = useState<'all' | 'pending' | 'graded'>('all');
  const status = FILTERS.find((f) => f.key === filterKey)!.status;
  const [group, setGroup] = useState<string | null>(null);
  const list = useSubmissions(courseId, itemId, status, true, group);
  const [selected, setSelected] = useState<SubmissionRowDto | null>(null);
  const [editing, setEditing] = useState(false);
  const focusAfterClose = useRef<string | null>(null);
  const editButton = useRef<HTMLButtonElement>(null);
  const table = useRef<HTMLDivElement>(null);

  const rows = useMemo(() => {
    const seen = new Set<string>();
    return (list.data?.pages ?? []).flatMap((p) => p.items).filter((r) => !seen.has(r.userId) && !!seen.add(r.userId));
  }, [list.data]);

  const dateTime = (iso: string | null) => (iso
    ? <time dateTime={iso}>{format.dateTime(new Date(iso), { dateStyle: 'medium', timeStyle: 'short' })}</time>
    : <><span aria-hidden="true">—</span><span className="sr-only">{t('noDate')}</span></>);

  const done = (kind: 'graded' | 'returned') => {
    if (!selected) return;
    // Tras calificar, el foco pasa a la siguiente entrega pendiente de la lista; si no hay, vuelve a la fila que se acaba de calificar.
    const index = rows.findIndex((r) => r.userId === selected.userId);
    const next = kind === 'graded' ? rows.slice(index + 1).find((r) => pending(r) && r.userId !== selected.userId) : undefined;
    focusAfterClose.current = next?.userId ?? selected.userId;
    setSelected(null);
  };

  const restoreFocus = (e: Event) => {
    e.preventDefault();
    const id = focusAfterClose.current ?? selected?.userId ?? null;
    focusAfterClose.current = null;
    const button = id ? Array.from(table.current?.querySelectorAll<HTMLElement>('button[data-user-id]') ?? []).find((b) => b.dataset.userId === id) : null;
    // La fila pudo salir del filtro al calificarla: el foco va al filtro activo en lugar de perderse en el documento.
    (button ?? document.querySelector<HTMLElement>('[data-filter][aria-pressed="true"]'))?.focus();
  };

  const emptyText = status === 'pending' ? t('emptyPending') : t('empty');
  return (
    <div className="grid gap-7">
      <AppLink href={`/courses/${encodeURIComponent(courseId)}`} className="inline-flex items-center gap-3 text-sm text-fg-link hover:underline focus-visible:focus-ring">
        <ArrowLeft className="size-icon" aria-hidden strokeWidth={1.75} />{t('back')}
      </AppLink>
      <header className="grid gap-3">
        <p className="text-xs text-fg-muted">{courseTitle}</p>
        <div className="flex flex-wrap items-start justify-between gap-4">
          <h1 className="break-words text-2xl font-semibold tracking-tight text-fg-primary">{t('heading', { title: assignment.title })}</h1>
          {canEdit ? (
            <Button ref={editButton} variant="secondary" size="sm" leading={<Pencil className="size-icon" aria-hidden strokeWidth={1.75} />} onClick={() => setEditing(true)}>{t('edit')}</Button>
          ) : null}
        </div>
        <p className="flex flex-wrap items-center gap-x-5 gap-y-2 text-sm text-fg-muted">
          <span>{assignment.dueAt ? t('due', { date: format.dateTime(new Date(assignment.dueAt), { dateStyle: 'long', timeStyle: 'short' }) }) : t('noDue')}</span>
          <span>{t('maxPoints', { max: format.number(assignment.maxPoints) })}</span>
          {assignment.pendingToGrade !== null ? <span>{t('pending', { count: assignment.pendingToGrade })}</span> : null}
        </p>
      </header>
      {assignment.readOnly ? <ReadOnlyNotice /> : null}

      <div className="flex flex-wrap items-end gap-x-6 gap-y-4">
        <div role="group" aria-label={t('filterLabel')} className="flex flex-wrap items-center gap-3">
          {FILTERS.map((f) => (
            <Button key={f.key} data-filter={f.key} size="sm" variant={filterKey === f.key ? 'primary' : 'secondary'} aria-pressed={filterKey === f.key} onClick={() => setFilterKey(f.key)}>{t(f.label)}</Button>
          ))}
        </div>
        <GroupFilter courseId={courseId} value={group} onChange={setGroup} />
      </div>

      {list.isError && rows.length === 0 ? (
        <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void list.refetch()}>{t('retry')}</Button>}>{t('loadError')}</Alert>
      ) : list.isPending ? (
        <div className="grid gap-3" role="status" aria-label={t('loading')}><Skeleton className="h-10" /><Skeleton className="h-10" /><Skeleton className="h-10" /></div>
      ) : (
        <div ref={table} className="grid gap-5">
          <Table stack aria-label={t('tableLabel')}>
            <TableHeader>
              <TableRow>
                <TableHead>{t('colStudent')}</TableHead><TableHead>{t('colStatus')}</TableHead><TableHead>{t('colSubmitted')}</TableHead><TableHead>{t('colPoints')}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {rows.length === 0 ? <TableEmpty colSpan={4}>{emptyText}</TableEmpty> : rows.map((r) => (
                <TableRow key={r.userId} selected={selected?.userId === r.userId}>
                  <TableCell primary className="font-medium">
                    {submitted(r) ? (
                      <button type="button" data-user-id={r.userId} aria-haspopup="dialog" onClick={() => setSelected(r)}
                        className="rounded-sm text-left text-fg-link underline-offset-2 hover:underline focus-visible:focus-ring">{r.displayName}</button>
                    ) : r.displayName}
                  </TableCell>
                  <TableCell label={t('colStatus')}>
                    <div className="grid gap-1">
                      <span><Badge tone={TONE[r.status]}>{t(r.status)}</Badge></span>
                      {!submitted(r) ? <span className="text-xs text-fg-muted">{t('notSubmittedNote')}</span> : null}
                    </div>
                  </TableCell>
                  <TableCell label={t('colSubmitted')}>{dateTime(r.submittedAt)}</TableCell>
                  <TableCell label={t('colPoints')}>
                    {r.points !== null
                      ? t('pointsOf', { points: format.number(r.points), max: format.number(assignment.maxPoints) })
                      : <><span aria-hidden="true">—</span><span className="sr-only">{t('noPoints')}</span></>}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          {list.isError ? <Alert tone="warning">{t('loadMoreError')}</Alert> : null}
          <LoadMore hasNextPage={Boolean(list.hasNextPage)} isFetching={list.isFetchingNextPage} paused={list.isError} label={t('loadMore')} onLoadMore={() => void list.fetchNextPage()} />
        </div>
      )}

      <Sheet open={selected !== null} onOpenChange={(o) => { if (!o) setSelected(null); }}>
        {selected ? (
          <SheetContent side="right" title={tGrade('title', { name: selected.displayName })} closeLabel={tGrade('close')} onCloseAutoFocus={restoreFocus} className="w-full sm:w-[34rem]">
            <GradePanel courseId={courseId} itemId={itemId} userId={selected.userId} displayName={selected.displayName} maxPoints={assignment.maxPoints} readOnly={assignment.readOnly} onDone={done} />
          </SheetContent>
        ) : null}
      </Sheet>

      {canEdit ? (
        <AddAssignmentDialog open={editing} onOpenChange={setEditing} courseId={courseId} assignment={assignment}
          onCloseAutoFocus={(e) => { e.preventDefault(); editButton.current?.focus(); }} />
      ) : null}
    </div>
  );
}
