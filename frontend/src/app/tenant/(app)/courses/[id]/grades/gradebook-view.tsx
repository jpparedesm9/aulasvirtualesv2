'use client';
import { ChevronDown, Download, Upload } from 'lucide-react';
import { usePathname, useRouter } from 'next/navigation';
import { useLocale, useTranslations } from 'next-intl';
import { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import { Alert, Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, EmptyState, Field, Input, Pagination, Skeleton, Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui';
import type { CourseDto } from '@/lib/api/types';
import { isApiError } from '@/lib/api/problem';
import { exportCsvUrl } from '@/lib/gradebook/api';
import { errorKey, fieldProblems, isFinal, isTransient, problemOf } from '@/lib/gradebook/errors';
import { formatPercent, formatPoints, NO_GRADE } from '@/lib/gradebook/format';
import { useGradebookGrid, useGradeCell, useInvalidateGradebook, usePublishItem } from '@/lib/gradebook/hooks';
import type { CellValue, ExportView, GridCategory, GridColumn } from '@/lib/gradebook/types';
import { GroupFilter } from '../group-filter';
import { useDebounced } from '../use-debounced';
import type { CellInput } from './cell-editor';
import { closedIn, GradeGrid, type CellRef, type CommitOutcome } from './grade-grid';

/** El editor de la estructura solo se baja al abrir su pestaña (no cuenta en lo que la ruta necesita para quedar usable). */
const StructurePanel = lazy(() => import('./structure-panel').then((m) => ({ default: m.StructurePanel })));
// Los diálogos de la cuadrícula, igual: solo se abren a petición y cada uno se baja al abrirlo.
const CellHistoryDialog = lazy(() => import('./cell-history-dialog').then((m) => ({ default: m.CellHistoryDialog })));
const CloseBlockDialog = lazy(() => import('./close-block-dialog').then((m) => ({ default: m.CloseBlockDialog })));
const ExemptDialog = lazy(() => import('./exempt-dialog').then((m) => ({ default: m.ExemptDialog })));
const GradebookImportDialog = lazy(() => import('./import-dialog').then((m) => ({ default: m.GradebookImportDialog })));

/** Las pestañas de quien también administra el curso. */
export type GradebookTab = 'grid' | 'structure';

type Dialog =
  | { kind: 'exempt' | 'history'; userId: string; ref: string }
  | { kind: 'close'; category: GridCategory | null; mode: 'close' | 'reopen' }
  | { kind: 'import' };

interface Conflict { target: CellRef; mine: CellInput; current: CellValue }

/**
 * «Calificaciones» del curso (spec frente E §8): cuadrícula con filtro por paralelo, búsqueda y páginas de 50; edición con teclado de las
 * notas manuales y cualitativas (siempre con la versión que se vio: un 409 muestra el valor actual y deja sobrescribir sobre la vigente);
 * exonerar, historial, publicar u ocultar, cerrar y reabrir con vista previa; exportar e importar CSV. Quien solo tiene `grades:viewall`
 * lee y exporta (también la vista completa) sin editar. Con `course:update`, una segunda pestaña abre el editor de la estructura.
 */
export function GradebookView({ courseId, course, canGrade, canViewAll, canUpdate, initialTab = 'grid' }: { courseId: string; course: CourseDto; canGrade: boolean; canViewAll: boolean; canUpdate: boolean; initialTab?: GradebookTab }) {
  const t = useTranslations('gradebook');
  const tc = useTranslations('common');
  const locale = useLocale();
  const [group, setGroup] = useState<string | null>(null);
  const [q, setQ] = useState('');
  const [page, setPage] = useState(0);
  const grid = useGradebookGrid(courseId, { group, q, page });
  const data = grid.data;
  const invalidate = useInvalidateGradebook(courseId);
  const gradeCell = useGradeCell(courseId);
  const publish = usePublishItem(courseId);
  const canEdit = canGrade && !course.readOnly;
  const canManage = canUpdate && !course.readOnly;
  const [selected, setSelected] = useState<{ userId: string; ref: string } | null>(null);
  const [dialog, setDialog] = useState<Dialog | null>(null);
  const [conflict, setConflict] = useState<Conflict | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [announcement, setAnnouncement] = useState('');
  const [overwriting, setOverwriting] = useState(false);
  // La pestaña va en la URL (`?tab=structure`): recargar, volver atrás o compartir el enlace abre la misma vista.
  const [tab, setTab] = useState<GradebookTab>(initialTab);
  const router = useRouter();
  const pathname = usePathname();
  const changeTab = (v: string) => {
    const next: GradebookTab = v === 'structure' ? 'structure' : 'grid';
    setTab(next);
    router.replace(next === 'structure' ? `${pathname}?tab=structure` : pathname, { scroll: false });
  };

  const show = (v: { points?: number | null; label?: string | null }) => (v.label ? v.label : v.points !== null && v.points !== undefined ? formatPoints(v.points, locale) : NO_GRADE);
  const resolve = (userId: string, ref: string): CellRef | null => {
    const row = data?.rows.find((r) => r.userId === userId);
    const column = data?.columns.find((c) => c.ref === ref);
    return row && column ? { row, column } : null;
  };

  /** Escribe una celda con `version`; un conflicto (409) se muestra encima de la cuadrícula para sobrescribir o conservar el valor vigente. */
  const write = async (target: CellRef, value: CellInput, version: number): Promise<CommitOutcome> => {
    const { row, column } = target;
    setNotice(null);
    try {
      const saved = await gradeCell.mutateAsync({ itemId: column.itemId!, userId: row.userId, ...value, version });
      setConflict(null);
      setAnnouncement(t('saved', { name: row.name, item: column.name, value: show(saved) }));
      void invalidate();
      return 'saved';
    } catch (e) {
      if (isApiError(e) && e.code === 'GRADEBOOK_CONFLICT') {
        const current = problemOf(e)?.current as CellValue | undefined;
        if (current) { setConflict({ target, mine: value, current }); return 'dismissed'; }
      }
      const field = fieldProblems(e).find((p) => p.field === 'points' || p.field === 'label');
      if (field) return { reason: field.reason, max: field.max };
      // La celda ya no se puede escribir (bloque cerrado, solo lectura, sin permiso, ya no existe): se cierra el editor y se avisa.
      if (isFinal(e)) { setNotice(t(errorKey(e) as 'errors.generic')); void invalidate(); return 'dismissed'; }
      // Red o servidor caído (o un error inesperado): el editor sigue abierto con lo escrito para volver a intentarlo.
      return { reason: isTransient(e) ? 'network' : 'invalid' };
    }
  };
  /** Un doble clic no manda dos veces: el segundo chocaría con el primero. */
  const overwritingRef = useRef(false);
  const overwrite = async (c: Conflict) => {
    if (overwritingRef.current) return;
    overwritingRef.current = true;
    setOverwriting(true);
    const outcome = await write(c.target, c.mine, c.current.version);
    overwritingRef.current = false;
    setOverwriting(false);
    if (typeof outcome === 'object') setNotice(outcome.reason === 'network' ? t('cellErrors.network') : t('cellErrors.invalid'));
  };
  const keepCurrent = () => { setConflict(null); void invalidate(); };

  const togglePublish = (column: GridColumn) => {
    if (!column.itemId) return;
    publish.mutate({ itemId: column.itemId, published: !column.published }, { onError: (e) => setNotice(t(errorKey(e) as 'errors.generic')) });
  };

  // La cuadrícula está memorizada: sus manejadores son estables y llaman a la versión más reciente de cada función (no se vuelve a pintar
  // al escribir en la búsqueda ni cuando cambia solo la celda seleccionada).
  const latest = useRef({ write, togglePublish });
  useEffect(() => { latest.current = { write, togglePublish }; });
  const commit = useCallback((target: CellRef, value: CellInput) => latest.current.write(target, value, target.row.cells[target.column.ref]?.version ?? 0), []);
  const onSelect = useCallback((c: CellRef | null) => setSelected(c ? { userId: c.row.userId, ref: c.column.ref } : null), []);
  const onTogglePublish = useCallback((column: GridColumn) => latest.current.togglePublish(column), []);
  const onCloseCategory = useCallback((category: GridCategory, mode: 'close' | 'reopen') => setDialog({ kind: 'close', category, mode }), []);

  const root = data?.categories.find((c) => c.kind === 'ROOT') ?? null;
  const sel = selected ? resolve(selected.userId, selected.ref) : null;
  const selClosed = sel ? closedIn(data!.categories)(sel.column.categoryId) || !!sel.row.cells[sel.column.ref]?.closed : false;
  const selCell = sel ? sel.row.cells[sel.column.ref] : undefined;
  const nameOf = (id: string) => data?.categories.find((c) => c.id === id)?.name ?? '';
  const exportItem = (view: ExportView, label: string) => (
    <DropdownMenuItem asChild><a href={exportCsvUrl(courseId, view, group)} download>{label}</a></DropdownMenuItem>
  );
  const dialogTarget = dialog && (dialog.kind === 'exempt' || dialog.kind === 'history') ? resolve(dialog.userId, dialog.ref) : null;
  const closeDialog = (o: boolean) => { if (!o) setDialog(null); };

  const gridBody = (
    <>
      {!canEdit && canViewAll && !course.readOnly ? <Alert tone="info">{t('viewOnly')}</Alert> : null}

      <div className="flex flex-col gap-5 lg:flex-row lg:items-end lg:justify-between">
        <div className="flex flex-1 flex-col gap-5 sm:flex-row sm:items-end">
          <SearchBox label={t('search')} onChange={(v) => { setQ(v); setPage(0); }} />
          <GroupFilter courseId={courseId} value={group} onChange={(g) => { setGroup(g); setPage(0); }} />
        </div>
        <div className="flex flex-wrap gap-4">
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <Button variant="secondary" leading={<Download className="size-icon" aria-hidden strokeWidth={1.75} />} trailing={<ChevronDown className="size-icon-sm" aria-hidden strokeWidth={1.75} />}>{t('export')}</Button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end">
              {exportItem('official', t('exportOfficial'))}
              {exportItem('full', t('exportFull'))}
            </DropdownMenuContent>
          </DropdownMenu>
          {canEdit ? <Button variant="secondary" leading={<Upload className="size-icon" aria-hidden strokeWidth={1.75} />} onClick={() => setDialog({ kind: 'import' })}>{t('import')}</Button> : null}
          {canManage && root ? (
            <Button variant="secondary" onClick={() => setDialog({ kind: 'close', category: null, mode: root.status === 'CLOSED' ? 'reopen' : 'close' })}>
              {root.status === 'CLOSED' ? t('reopenCourse') : t('closeCourse')}
            </Button>
          ) : null}
        </div>
      </div>

      {data?.warnings.map((w) => (
        <Alert key={`${w.reason}:${w.categoryId}`} tone={w.reason === 'weights_must_sum_100' ? 'danger' : 'info'}>
          {w.reason === 'weights_must_sum_100' ? t('warnings.weights_must_sum_100', { name: nameOf(w.categoryId), sum: formatPercent(w.sum ?? 0, locale) }) : t('warnings.unweighted', { name: nameOf(w.categoryId) })}
        </Alert>
      ))}
      {notice ? <Alert tone="warning" onDismiss={() => setNotice(null)} dismissLabel={tc('close')}>{notice}</Alert> : null}
      {conflict ? (
        <Alert tone="danger" title={t('conflictTitle')}
          action={(
            <div className="flex flex-wrap gap-3">
              <Button size="sm" loading={overwriting} onClick={() => void overwrite(conflict)}>{t('conflictOverwrite', { value: show('points' in conflict.mine ? { points: conflict.mine.points } : { label: conflict.mine.label }) })}</Button>
              <Button size="sm" variant="secondary" onClick={keepCurrent}>{t('conflictKeep')}</Button>
            </div>
          )}>
          {t('conflictBody', { name: conflict.target.row.name, item: conflict.target.column.name, current: conflict.current.exempt ? t('exemptState') : show(conflict.current) })}
        </Alert>
      ) : null}

      {grid.isError ? <Alert tone="danger">{t(errorKey(grid.error) as 'errors.generic')}</Alert>
        : !data ? <div className="grid gap-4" aria-hidden><Skeleton className="h-10" /><Skeleton className="h-64" /></div>
          : data.rows.length === 0 ? <EmptyState title={q || group ? t('emptyFiltered') : t('empty')} />
            : (
              <GradeGrid courseId={courseId} data={data} label={t('title')} canEdit={canEdit} canManage={canManage} publishing={publish.isPending ? publish.variables?.itemId ?? null : null}
                onCommit={commit} onSelect={onSelect} onTogglePublish={onTogglePublish} onCloseCategory={onCloseCategory} />
            )}

      {sel ? (
        <section aria-label={t('selectedCell')} className="flex flex-wrap items-center gap-4 rounded-lg bg-bg-sunken px-6 py-4">
          <p className="text-sm text-fg-default"><span className="font-medium">{sel.row.name}</span> · {sel.column.name}</p>
          <div className="flex flex-wrap gap-3">
            {canEdit && !selClosed ? (
              <Button size="sm" variant="secondary" onClick={() => setDialog({ kind: 'exempt', userId: sel.row.userId, ref: sel.column.ref })}>{selCell?.state === 'EXEMPT' ? t('unexempt') : t('exemptAction')}</Button>
            ) : null}
            <Button size="sm" variant="secondary" onClick={() => setDialog({ kind: 'history', userId: sel.row.userId, ref: sel.column.ref })}>{t('history')}</Button>
          </div>
        </section>
      ) : null}

      {data && data.totalRows > data.size ? (
        <Pagination page={data.page} size={data.size} total={data.totalRows} onPageChange={setPage}
          labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'), status: (from, to, total) => tc('paginationStatus', { from, to, total }) }} />
      ) : null}
      <p className="sr-only" aria-live="polite">{announcement}</p>

      <Suspense fallback={null}>
      {dialog?.kind === 'exempt' && dialogTarget ? (
        <ExemptDialog courseId={courseId} row={dialogTarget.row} column={dialogTarget.column} cell={dialogTarget.row.cells[dialogTarget.column.ref]} open onOpenChange={closeDialog}
          onDone={() => { setAnnouncement(t('exemptDone', { name: dialogTarget.row.name, item: dialogTarget.column.name })); void invalidate(); }} />
      ) : null}
      {dialog?.kind === 'history' && dialogTarget ? <CellHistoryDialog courseId={courseId} row={dialogTarget.row} column={dialogTarget.column} open onOpenChange={closeDialog} /> : null}
      {dialog?.kind === 'close' ? <CloseBlockDialog courseId={courseId} category={dialog.category} mode={dialog.mode} open onOpenChange={closeDialog} onDone={() => void invalidate()} /> : null}
      {dialog?.kind === 'import' ? <GradebookImportDialog courseId={courseId} open onOpenChange={closeDialog} onDone={() => void invalidate()} /> : null}
      </Suspense>
    </>
  );

  return (
    <div className="grid gap-7">
      <header className="grid gap-2">
        <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{t('title')}</h1>
        <p className="text-sm text-fg-muted">{course.fullName}{data ? ` · ${t('scaleOf', { scale: data.scale, passing: formatPoints(data.passing, locale) })}` : null}</p>
      </header>
      {course.readOnly ? <ReadOnlyNotice /> : null}
      {canUpdate ? (
        // Quien también administra el curso abre la estructura del libro en otra pestaña (su código se baja solo al abrirla).
        <Tabs value={tab} onValueChange={changeTab}>
          <TabsList aria-label={t('views')}>
            <TabsTrigger value="grid">{t('tabGrid')}</TabsTrigger>
            <TabsTrigger value="structure">{t('tabStructure')}</TabsTrigger>
          </TabsList>
          <TabsContent value="grid" className="grid gap-7">{gridBody}</TabsContent>
          <TabsContent value="structure">
            <Suspense fallback={<div className="grid gap-4" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-40" /></div>}>
              <StructurePanel courseId={courseId} course={course} canManage={canManage} />
            </Suspense>
          </TabsContent>
        </Tabs>
      ) : gridBody}
    </div>
  );
}

/** La búsqueda guarda lo que se escribe aquí y solo sube el valor ya esperado (300 ms): escribir no vuelve a pintar la cuadrícula. */
function SearchBox({ label, onChange }: { label: string; onChange: (q: string) => void }) {
  const [text, setText] = useState('');
  const q = useDebounced(text.trim());
  const report = useRef(onChange);
  useEffect(() => { report.current = onChange; });
  const first = useRef(true);
  useEffect(() => { if (first.current) { first.current = false; return; } report.current(q); }, [q]);
  return (
    <Field htmlFor="gb-search" label={label} className="w-full sm:w-72">
      <Input id="gb-search" type="search" value={text} onChange={(e) => setText(e.target.value)} autoComplete="off" />
    </Field>
  );
}
