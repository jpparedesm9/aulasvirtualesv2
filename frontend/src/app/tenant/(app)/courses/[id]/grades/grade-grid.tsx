'use client';
import { Eye, EyeOff, FileText, History, ListChecks, Lock, LockOpen, Package } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { memo, useEffect, useMemo, useRef, useState, type KeyboardEvent, type ReactNode } from 'react';
import { Badge, Button, IconButton } from '@/components/ui';
import { AppLink } from '@/components/ui/app-link';
import { formatPercent, formatPoints, NO_GRADE } from '@/lib/gradebook/format';
import type { Grade, GridCategory, GridCell, GridColumn, GridRow, GridView } from '@/lib/gradebook/types';
import { learnHref } from '@/lib/material/classroom';
import { cn } from '@/lib/utils/cn';
import { CellEditor, type CellInput, type Move, type SubmitError } from './cell-editor';

/** Una celda de un ítem: la persona (fila) y la columna. */
export interface CellRef { row: GridRow; column: GridColumn }
/** `saved`: escrita; `dismissed`: no se escribió y el editor se cierra (conflicto, bloque cerrado…: la vista lo muestra); si no, el error para la celda. */
export type CommitOutcome = 'saved' | 'dismissed' | SubmitError;

type Display =
  | { kind: 'item'; key: string; column: GridColumn }
  | { kind: 'total'; key: string; category: GridCategory }
  | { kind: 'course'; key: string; which: 'preview' | 'official' };
interface Group { key: string; category: GridCategory | null; span: number }

/**
 * Orden de las columnas en pantalla: por cada bloque o categoría (en el orden del libro) sus ítems, luego sus subcategorías y al final su
 * total; los ítems sueltos en la raíz van primero y el total del curso (vista previa y oficial) al final. La primera fila de la cabecera
 * agrupa por los hijos directos de la raíz.
 */
export function gridLayout(data: GridView): { cols: Display[]; groups: Group[] } {
  const root = data.categories.find((c) => c.kind === 'ROOT') ?? null;
  const children = new Map<string | null, GridCategory[]>();
  for (const c of data.categories) {
    if (c === root) continue;
    const parent = c.parentId === (root?.id ?? null) ? 'root' : c.parentId;
    children.set(parent, [...(children.get(parent) ?? []), c]);
  }
  const columnsOf = new Map<string, GridColumn[]>();
  for (const col of data.columns) {
    const k = col.categoryId === root?.id ? 'root' : col.categoryId;
    columnsOf.set(k, [...(columnsOf.get(k) ?? []), col]);
  }
  const item = (column: GridColumn): Display => ({ kind: 'item', key: `i:${column.ref}`, column });
  const walk = (c: GridCategory): Display[] => [...(columnsOf.get(c.id) ?? []).map(item), ...(children.get(c.id) ?? []).flatMap(walk), { kind: 'total', key: `t:${c.id}`, category: c }];
  const cols: Display[] = [];
  const groups: Group[] = [];
  const loose = (columnsOf.get('root') ?? []).map(item);
  if (loose.length > 0) { cols.push(...loose); groups.push({ key: 'loose', category: null, span: loose.length }); }
  for (const c of children.get('root') ?? []) {
    const part = walk(c);
    cols.push(...part);
    groups.push({ key: c.id, category: c, span: part.length });
  }
  cols.push({ kind: 'course', key: 'c:preview', which: 'preview' }, { kind: 'course', key: 'c:official', which: 'official' });
  groups.push({ key: 'course', category: root, span: 2 });
  return { cols, groups };
}

/** ¿Está la categoría (o alguna de sus antecesoras, la raíz incluida) cerrada? */
export function closedIn(categories: GridCategory[]): (categoryId: string | null) => boolean {
  const byId = new Map(categories.map((c) => [c.id, c]));
  return (id) => {
    for (let c = id ? byId.get(id) : undefined; c; c = c.parentId ? byId.get(c.parentId) : undefined) if (c.status === 'CLOSED') return true;
    return false;
  };
}

const clamp = (n: number, max: number) => Math.max(0, Math.min(n, max));
const stickyCol = 'sticky left-0 z-10 bg-bg-surface shadow-[1px_0_0_var(--color-border-subtle)]';

export interface GradeGridProps {
  courseId: string; data: GridView; label: string; canEdit: boolean; canManage: boolean; publishing: string | null;
  onCommit: (target: CellRef, value: CellInput) => Promise<CommitOutcome>;
  onSelect: (target: CellRef | null) => void;
  onTogglePublish: (column: GridColumn) => void;
  onCloseCategory: (category: GridCategory, mode: 'close' | 'reopen') => void;
}

/**
 * Cuadrícula del docente: tabla semántica (`role="grid"`) con la primera columna fija y un solo punto de tabulación (roving tabindex).
 * Flechas, Inicio y Fin mueven el foco; Tab avanza dentro de la fila (al final sale de la cuadrícula); Intro edita una celda manual o
 * cualitativa y confirma; Esc cancela. Las actividades (tareas y cuestionarios) son de solo lectura: se califican en su pantalla, enlazada
 * en la cabecera con su tipo; una columna que los estudiantes aún no ven (`marksVisible=false`) dice «Oculta hasta el cierre».
 * Memorizada: con manejadores estables solo se vuelve a pintar cuando cambian los datos, los permisos o el ítem que se publica.
 */
export const GradeGrid = memo(GradeGridImpl);

function GradeGridImpl({ courseId, data, label, canEdit, canManage, publishing, onCommit, onSelect, onTogglePublish, onCloseCategory }: GradeGridProps) {
  const t = useTranslations('gradebook');
  const locale = useLocale();
  const { cols, groups } = useMemo(() => gridLayout(data), [data]);
  const isClosed = useMemo(() => closedIn(data.categories), [data.categories]);
  const lastRow = data.rows.length - 1;
  const lastCol = cols.length - 1;
  const [active, setActive] = useState({ r: 0, c: 0, seq: 0 });
  const [editing, setEditing] = useState<{ r: number; c: number } | null>(null);
  const focusPending = useRef(false);
  const tableRef = useRef<HTMLTableElement>(null);
  const ar = clamp(active.r, lastRow);
  const ac = clamp(active.c, lastCol);

  useEffect(() => {
    if (!focusPending.current) return;
    focusPending.current = false;
    tableRef.current?.querySelector<HTMLElement>(`[data-r="${ar}"][data-c="${ac}"]`)?.focus();
  }, [ar, ac, active.seq, editing]);

  const moveTo = (r: number, c: number) => {
    focusPending.current = true;
    setActive((a) => ({ r: clamp(r, lastRow), c: clamp(c, lastCol), seq: a.seq + 1 }));
  };
  const itemAt = (c: number) => { const d = cols[c]; return d?.kind === 'item' ? d.column : null; };
  const editable = (column: GridColumn | null): column is GridColumn => !!column && canEdit && column.source !== 'ACTIVITY' && !!column.itemId && !isClosed(column.categoryId);

  const onCellKeyDown = (e: KeyboardEvent<HTMLTableCellElement>, r: number, c: number) => {
    if (e.target !== e.currentTarget) return;           // las teclas del editor las maneja el editor
    const go = (nr: number, nc: number) => { e.preventDefault(); moveTo(nr, nc); };
    switch (e.key) {
      case 'ArrowRight': return go(r, c + 1);
      case 'ArrowLeft': return go(r, c - 1);
      case 'ArrowDown': return go(r + 1, c);
      case 'ArrowUp': return go(r - 1, c);
      case 'Home': return go(e.ctrlKey ? 0 : r, 0);
      case 'End': return go(e.ctrlKey ? lastRow : r, lastCol);
      case 'Tab':
        if (!e.shiftKey && c < lastCol) go(r, c + 1);
        else if (e.shiftKey && c > 0) go(r, c - 1);
        return;                                          // en el borde de la fila, Tab sale de la cuadrícula
      case 'Enter':
      case 'F2':
        if (editable(itemAt(c))) { e.preventDefault(); setEditing({ r, c }); }
        return;
      default:
    }
  };

  const submit = (target: CellRef, r: number, c: number) => async (value: CellInput | undefined, move: Move): Promise<SubmitError | null> => {
    const outcome = value === undefined ? 'saved' : await onCommit(target, value);
    if (typeof outcome === 'object') return outcome;
    setEditing(null);
    if (move === 'down') moveTo(r + 1, c);
    else if (move === 'next') moveTo(r, c + 1);
    else if (move === 'prev') moveTo(r, c - 1);
    else if (outcome === 'dismissed') moveTo(r, c);
    return null;
  };

  return (
    // `relative`: los textos `sr-only` de las celdas (absolutos) se quedan dentro del desplazamiento; si no, ensanchan la página a 320 px.
    <div className="relative w-full overflow-x-auto rounded-xl ring-1 ring-inset ring-border-subtle">
      <table ref={tableRef} role="grid" aria-label={label} className="w-full border-collapse text-sm">
        <thead className="bg-bg-sunken">
          <tr>
            <th rowSpan={2} scope="col" className={cn(stickyCol, 'bg-bg-sunken ds-overline px-6 py-4 text-left align-bottom')}>{t('student')}</th>
            {groups.map((g) => (
              <th key={g.key} colSpan={g.span} scope="colgroup" className="border-l border-border-subtle px-5 py-3 text-left align-top">
                {g.key === 'course' ? <span className="ds-overline">{t('courseTotal')}</span>
                  : g.category ? <GroupHeader category={g.category} closed={isClosed(g.category.id)} canManage={canManage && g.category.kind === 'BLOCK' && !isClosed(g.category.parentId)} onCloseCategory={onCloseCategory} locale={locale} />
                    : <span className="sr-only">{t('looseItems')}</span>}
              </th>
            ))}
          </tr>
          <tr>
            {cols.map((d) => (
              <th key={d.key} scope="col" className={cn('px-5 py-3 text-left align-bottom font-medium', d.kind !== 'item' && 'bg-fill-subtle')}>
                {d.kind === 'item' ? <ItemHeader courseId={courseId} column={d.column} closed={isClosed(d.column.categoryId)} canManage={canManage} publishing={publishing === d.column.itemId} onTogglePublish={onTogglePublish} locale={locale} />
                  : d.kind === 'total' ? <span className="text-xs">{t('totalOf', { name: d.category.name })}</span>
                    : <span className="text-xs">{d.which === 'preview' ? t('total') : t('official')}</span>}
              </th>
            ))}
          </tr>
        </thead>
        <tbody className="divide-y divide-border-subtle bg-bg-surface">
          {data.rows.map((row, r) => (
            <tr key={row.userId}>
              <th scope="row" className={cn(stickyCol, 'px-6 py-3 text-left font-medium text-fg-default')}>
                <span className="flex min-w-[10rem] flex-wrap items-center gap-3">
                  {row.name}
                  {row.enrolment !== 'ACTIVE' ? <Badge tone={row.enrolment === 'SUSPENDED' ? 'warning' : 'neutral'} size="sm" dot>{t(`enrolment.${row.enrolment}`)}</Badge> : null}
                </span>
              </th>
              {cols.map((d, c) => {
                const column = d.kind === 'item' ? d.column : null;
                const isEditing = editing?.r === r && editing.c === c;
                const target = column ? { row, column } : null;
                const cell = column ? row.cells[column.ref] : undefined;
                return (
                  <td key={d.key} data-r={r} data-c={c} tabIndex={r === ar && c === ac && !isEditing ? 0 : -1}
                    aria-readonly={editable(column) ? undefined : true}
                    onFocus={(e) => { if (e.target !== e.currentTarget) return; if (r !== ar || c !== ac) setActive((a) => ({ r, c, seq: a.seq })); onSelect(target); }}
                    onKeyDown={(e) => onCellKeyDown(e, r, c)}
                    onDoubleClick={() => { if (editable(column)) setEditing({ r, c }); }}
                    className={cn('whitespace-nowrap px-5 py-3 tabular-nums outline-none focus-visible:focus-ring focus-visible:-outline-offset-2', d.kind !== 'item' && 'bg-fill-subtle font-medium')}>
                    {column && isEditing ? (
                      <CellEditor column={column} cell={cell} label={`${column.name} — ${row.name}`} onSubmit={submit(target!, r, c)} onCancel={() => { setEditing(null); moveTo(r, c); }} />
                    ) : column ? <CellValue column={column} cell={cell} closed={isClosed(column.categoryId)} locale={locale} />
                      : d.kind === 'total' ? <GradeValue grade={row.categories[d.category.id]?.preview} locale={locale} />
                        : d.kind === 'course' ? <GradeValue grade={d.which === 'preview' ? row.preview : row.official} locale={locale} /> : null}
                  </td>
                );
              })}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function GroupHeader({ category, closed, canManage, onCloseCategory, locale }: { category: GridCategory; closed: boolean; canManage: boolean; onCloseCategory: GradeGridProps['onCloseCategory']; locale: string }) {
  const t = useTranslations('gradebook');
  return (
    <span className="flex flex-wrap items-center gap-3">
      <span className="font-semibold text-fg-primary">{category.name}</span>
      {category.weight !== null ? <Badge size="sm">{formatPercent(category.weight, locale)}</Badge> : null}
      {closed ? <Badge size="sm" tone="neutral"><Lock className="size-3" aria-hidden strokeWidth={2} />{t('closed')}</Badge> : null}
      {canManage ? (
        <Button size="sm" variant="ghost" aria-label={t(closed ? 'reopenNamed' : 'closeNamed', { name: category.name })}
          leading={closed ? <LockOpen className="size-icon-sm" aria-hidden strokeWidth={1.75} /> : <Lock className="size-icon-sm" aria-hidden strokeWidth={1.75} />}
          onClick={() => onCloseCategory(category, closed ? 'reopen' : 'close')}>
          {closed ? t('reopen') : t('close')}
        </Button>
      ) : null}
    </span>
  );
}

/** El enlace de una actividad: la tarea, a sus entregas; el cuestionario y el paquete SCORM, a su ítem del aula (donde está su panel de resultados). */
function activityHref(courseId: string, column: GridColumn): string {
  const id = column.activityItemId ?? column.ref;
  return column.kind === 'QUIZ' || column.kind === 'SCORM' ? learnHref(courseId, { item: id }) : `/courses/${encodeURIComponent(courseId)}/assignments/${encodeURIComponent(id)}`;
}

function ItemHeader({ courseId, column, closed, canManage, publishing, onTogglePublish, locale }: { courseId: string; column: GridColumn; closed: boolean; canManage: boolean; publishing: boolean; onTogglePublish: GradeGridProps['onTogglePublish']; locale: string }) {
  const t = useTranslations('gradebook');
  const task = column.source === 'ACTIVITY';
  const Icon = column.published ? Eye : EyeOff;
  const KindIcon = column.kind === 'QUIZ' ? ListChecks : column.kind === 'SCORM' ? Package : FileText;
  return (
    <span className="flex min-w-[6rem] flex-col gap-1">
      <span className="flex items-center gap-2">
        {task ? <KindIcon className="size-icon-sm shrink-0 text-fg-muted" aria-hidden strokeWidth={1.75} /> : null}
        {task ? <AppLink href={activityHref(courseId, column)} className="text-fg-link underline-offset-2 hover:underline">{column.name}</AppLink> : <span>{column.name}</span>}
        {!task && canManage && !closed && column.itemId ? (
          <IconButton size="sm" variant="ghost" label={t(column.published ? 'hideNamed' : 'publishNamed', { name: column.name })} data-published={column.published} loading={publishing}
            onClick={() => onTogglePublish(column)}>
            <Icon className="size-icon-sm" aria-hidden strokeWidth={1.75} />
          </IconButton>
        ) : !task ? (
          <span title={t(column.published ? 'published' : 'hidden')}><Icon className="size-icon-sm text-fg-muted" aria-hidden strokeWidth={1.75} /><span className="sr-only">{t(column.published ? 'published' : 'hidden')}</span></span>
        ) : null}
      </span>
      <span className="text-2xs font-normal text-fg-muted">
        {column.source === 'QUALITATIVE' ? t('qualitative') : column.maxPoints !== null ? t('maxOf', { max: formatPoints(column.maxPoints, locale) }) : null}
        {task ? ` · ${t(column.kind === 'QUIZ' ? 'quiz' : column.kind === 'SCORM' ? 'scorm' : 'task')}` : null}
        {task && column.live === false ? ` · ${t('notVisible')}` : null}
      </span>
      {/* La explicación va también como texto oculto: `title` no llega al teclado ni al lector de pantalla. */}
      {column.marksVisible ? null : (
        <Badge size="sm" tone="neutral" title={t('hiddenUntilCloseHelp')}>
          <EyeOff className="size-3" aria-hidden strokeWidth={2} />{t('hiddenUntilClose')}<span className="sr-only"> ({t('hiddenUntilCloseHelp')})</span>
        </Badge>
      )}
      {column.addedAfterClose ? <Badge size="sm" tone="warning">{t('addedAfterClose')}</Badge> : null}
    </span>
  );
}

function Muted({ children }: { children: ReactNode }) { return <span className="block text-2xs font-normal text-fg-muted">{children}</span>; }

function CellValue({ column, cell, closed, locale }: { column: GridColumn; cell: GridCell | undefined; closed: boolean; locale: string }) {
  const t = useTranslations('gradebook');
  const state = cell?.state ?? 'PENDING';
  let value: ReactNode;
  if (state === 'EXEMPT') value = <span title={cell?.exemptReason ?? undefined}>{t('exemptState')}</span>;
  else if (state === 'MISSED') value = <>{formatPoints(cell?.points ?? 0, locale)}<Muted>{t('missed')}</Muted></>;
  else if (state === 'GRADED' && cell && (cell.label !== null || cell.points !== null)) value = column.source === 'QUALITATIVE' ? cell.label : formatPoints(cell.points, locale);
  else value = <><span aria-hidden>{NO_GRADE}</span><span className="sr-only">{t('noGrade')}</span>{state === 'SUBMITTED' ? <Muted>{t('submitted')}</Muted> : null}</>;
  return (
    <span className="inline-flex items-start gap-2">
      <span>{value}</span>
      {closed || cell?.closed ? <span title={t('blockClosed')}><Lock className="mt-0.5 size-3 text-fg-muted" aria-hidden strokeWidth={2} /><span className="sr-only">{t('blockClosed')}</span></span> : null}
      {cell?.changedAfterClose ? <span title={t('changedAfterClose')}><History className="mt-0.5 size-3 text-status-warning-fg" aria-hidden strokeWidth={2} /><span className="sr-only">{t('changedAfterClose')}</span></span> : null}
    </span>
  );
}

function GradeValue({ grade, locale }: { grade: Grade | undefined; locale: string }) {
  const t = useTranslations('gradebook');
  if (!grade || grade.value === null) return <><span aria-hidden>{NO_GRADE}</span><span className="sr-only">{t('noGrade')}</span></>;
  return (
    <span className={cn(grade.passed === false && 'text-status-danger-fg')}>
      {formatPoints(grade.value, locale)}
      {grade.label ? <Muted>{grade.label}</Muted> : null}
    </span>
  );
}
