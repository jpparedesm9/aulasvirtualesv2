'use client';
import { MoreHorizontal } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { lazy, Suspense, useEffect, useState } from 'react';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, IconButton, Skeleton, useToast,
} from '@/components/ui';
import type { CourseDto } from '@/lib/api/types';
import { structureApi } from '@/lib/gradebook/api';
import { activityLabelKey } from '@/lib/gradebook/activity-kind';
import { errorKey } from '@/lib/gradebook/errors';
import { formatPercent, formatPoints } from '@/lib/gradebook/format';
import { useGradebookStructure, useInvalidateGradebook, useStructureWrite } from '@/lib/gradebook/hooks';
import { closedIn, findCategory, flatten, hasWeightedChildren, itemKey, itemParent, lockedForAdd, MAX_DEPTH, percentChildren, type Placed } from '@/lib/gradebook/tree';
import type { StructureCategory, StructureItem } from '@/lib/gradebook/types';
import { CourseScaleForm } from './course-scale-form';
import type { NodeRef } from './leave-dialogs';
import { useProblemText } from './problem-text';

// Los diálogos solo se abren a petición: cada uno en su chunk, que se baja al abrirlo (no al montar el panel).
const CategoryDialog = lazy(() => import('./category-dialog').then((m) => ({ default: m.CategoryDialog })));
const CloseBlockDialog = lazy(() => import('./close-block-dialog').then((m) => ({ default: m.CloseBlockDialog })));
const ItemDialog = lazy(() => import('./item-dialog').then((m) => ({ default: m.ItemDialog })));
const MoveDialog = lazy(() => import('./leave-dialogs').then((m) => ({ default: m.MoveDialog })));
const DeleteDialog = lazy(() => import('./leave-dialogs').then((m) => ({ default: m.DeleteDialog })));
const WeightsEditor = lazy(() => import('./weights-editor').then((m) => ({ default: m.WeightsEditor })));

type Dialog =
  | { kind: 'category'; mode: { create: string } | { edit: string } }
  | { kind: 'item'; mode: { create: string } | { edit: string } }
  | { kind: 'weights'; parentId: string }
  | { kind: 'move' | 'delete'; target: NodeRef }
  | { kind: 'close'; category: { id: string; name: string } | null; mode: 'close' | 'reopen' };

interface Entry { key: string; label: string; disabled?: boolean; danger?: boolean; onSelect: () => void }

/** Las acciones de un nodo, en un menú (nada se arrastra: mover también es un diálogo). La explicación de lo deshabilitado la describe. */
function NodeMenu({ nodeId, label, describedBy, entries }: { nodeId: string; label: string; describedBy?: string; entries: Entry[] }) {
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <IconButton label={label} variant="ghost" size="sm" aria-describedby={describedBy} data-actions-for={nodeId}><MoreHorizontal className="size-icon" aria-hidden strokeWidth={1.75} /></IconButton>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end">
        {entries.map((e) => <DropdownMenuItem key={e.key} disabled={e.disabled} tone={e.danger ? 'danger' : 'default'} onSelect={e.onSelect}>{e.label}</DropdownMenuItem>)}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

const LOCKED_NOTICE_ID = 'gb-structure-locked';
const TREE_ID = 'gb-structure-tree';

/** Por qué no se puede cambiar algo cerrado: el curso entero (se reabre en la raíz) o un bloque (se reabre en el bloque). */
type ClosedBy = 'course' | 'block' | null;
const closedBy = (root: StructureCategory, id: string): ClosedBy => (root.status === 'CLOSED' ? 'course' : closedIn(root, id) ? 'block' : null);

const nodeBox = 'flex flex-wrap items-start justify-between gap-4 rounded-lg border border-border-subtle bg-bg-surface px-6 py-5';

/**
 * Editor de la estructura del libro (spec frente E §4 y §8): el árbol como listas anidadas (raíz → bloques/categorías → categorías →
 * ítems), con el método y los porcentajes de cada categoría, la suma en vivo de cada «Porcentajes», las tareas y los ítems nuevos «sin
 * porcentaje», y por nodo un menú para editar, repartir porcentajes, añadir, publicar, mover y eliminar. Lo que una plantilla fija o un
 * bloque cerrado no permiten aparece deshabilitado y explicado. Además: aplicar la plantilla de la institución y la escala y nota mínima
 * del curso. `standalone`: para quien solo administra el curso (sin cuadrícula), con el título de la página.
 */
export function StructurePanel({ courseId, course, canManage, standalone = false }: { courseId: string; course: CourseDto; canManage: boolean; standalone?: boolean }) {
  const t = useTranslations('gradebook.structure');
  const tg = useTranslations('gradebook');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const structure = useGradebookStructure(courseId);
  const write = useStructureWrite(courseId);
  const problemText = useProblemText();
  const [dialog, setDialog] = useState<Dialog | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [templateOpen, setTemplateOpen] = useState(false);
  const [focusAfter, setFocusAfter] = useState<string | null>(null);
  const invalidate = useInvalidateGradebook(courseId);
  const root = structure.data?.root;
  const anyLocked = root ? flatten(root).some((p) => p.node.locked) : false;

  const publish = (item: StructureItem) => {
    if (!item.id) return;
    setNotice(null);
    write.mutate(() => structureApi.publish(courseId, item.id!, !item.published), {
      onSuccess: () => toast({ title: t(item.published ? 'hiddenDone' : 'publishedDone', { name: item.name }), tone: 'success' }),
      onError: (e) => setNotice(problemText.ofError(e)),
    });
  };
  const applyTemplate = async () => {
    setNotice(null);
    try {
      await write.mutateAsync(() => structureApi.applyTemplate(courseId));
      toast({ title: t('templateApplied'), tone: 'success' });
    } catch (e) {
      setNotice(problemText.ofError(e));
    }
    setTemplateOpen(false);
  };
  const open = (d: Dialog) => { setNotice(null); setDialog(d); };
  const close = (o: boolean) => { if (!o) setDialog(null); };
  const done = () => undefined;     // la escritura ya puso la estructura nueva en caché
  /**
   * Tras mover o borrar, el botón que abrió el diálogo ya no está (o cambió de sitio): el foco va al menú del padre de origen o, si no
   * existe, al árbol. Después de que el diálogo intente devolverlo (lo hace en la tarea siguiente al desmontarse).
   */
  const left = (target: NodeRef) => () => {
    const parent = !root ? null : target.type === 'category' ? findCategory(root, target.id)?.parent ?? null : itemParent(root, target.key);
    setFocusAfter(parent?.id ?? TREE_ID);
  };
  useEffect(() => {
    if (!focusAfter || dialog) return;
    const timer = setTimeout(() => {
      const el = document.querySelector<HTMLElement>(`[data-actions-for="${focusAfter}"]`) ?? document.getElementById(TREE_ID);
      el?.focus();
      setFocusAfter(null);
    }, 0);
    return () => clearTimeout(timer);
  }, [focusAfter, dialog, structure.data]);

  return (
    <div className="grid gap-7">
      {standalone ? (
        <>
          <header className="grid gap-2">
            <h1 className="text-2xl font-semibold tracking-tight text-fg-primary">{tg('title')}</h1>
            <p className="text-sm text-fg-muted">{course.fullName}</p>
          </header>
          {course.readOnly ? <ReadOnlyNotice /> : null}
        </>
      ) : null}
      <section aria-labelledby="gb-structure-title" className="grid gap-6">
        <div className="flex flex-wrap items-end justify-between gap-5">
          <div className="grid gap-2">
            <h2 id="gb-structure-title" className="text-lg font-semibold text-fg-primary">{t('title')}</h2>
            <p className="max-w-prose text-sm text-fg-muted">{t('intro')}</p>
          </div>
          {canManage ? <Button variant="secondary" onClick={() => setTemplateOpen(true)}>{t('applyTemplate')}</Button> : null}
        </div>
        {anyLocked ? <Alert id={LOCKED_NOTICE_ID} tone="info">{t('lockedNotice')}</Alert> : null}
        {notice ? <Alert tone="warning" onDismiss={() => setNotice(null)} dismissLabel={tc('close')}>{notice}</Alert> : null}
        {structure.isError ? <Alert tone="danger">{tg(errorKey(structure.error) as 'errors.generic')}</Alert>
          : !root ? <div className="grid gap-4" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-40" /></div>
            : (
              <ul id={TREE_ID} tabIndex={-1} aria-label={t('tree')} className="grid gap-4 focus-visible:focus-ring">
                <CategoryNode placed={{ node: root, depth: 0, parent: null }} root={root} canManage={canManage} onOpen={open} onPublish={publish} />
              </ul>
            )}
      </section>
      <CourseScaleForm courseId={courseId} canManage={canManage} />

      <Suspense fallback={null}>
      {dialog?.kind === 'category' ? <CategoryDialog courseId={courseId} mode={dialog.mode} open onOpenChange={close} onDone={done} /> : null}
      {dialog?.kind === 'item' ? <ItemDialog courseId={courseId} mode={dialog.mode} open onOpenChange={close} onDone={done} /> : null}
      {dialog?.kind === 'weights' ? <WeightsEditor courseId={courseId} parentId={dialog.parentId} open onOpenChange={close} onDone={done} /> : null}
      {dialog?.kind === 'move' ? <MoveDialog courseId={courseId} target={dialog.target} open onOpenChange={close} onDone={left(dialog.target)} /> : null}
      {dialog?.kind === 'delete' ? <DeleteDialog courseId={courseId} target={dialog.target} open onOpenChange={close} onDone={left(dialog.target)} /> : null}
      {dialog?.kind === 'close' ? <CloseBlockDialog courseId={courseId} category={dialog.category} mode={dialog.mode} open onOpenChange={close} onDone={() => void invalidate()} /> : null}
      </Suspense>
      <AlertDialog open={templateOpen} onOpenChange={setTemplateOpen}>
        <AlertDialogContent title={t('applyTemplate')} description={t('applyTemplateBody')} confirmLabel={t('applyTemplateConfirm')} cancelLabel={tc('cancel')} onConfirm={applyTemplate} />
      </AlertDialog>
    </div>
  );
}

interface NodeProps { root: StructureCategory; canManage: boolean; onOpen: (d: Dialog) => void; onPublish: (i: StructureItem) => void }

/** «1/1/2026 – 31/3/2026», «desde 1/1/2026» o «hasta 31/3/2026» (fechas sin hora: se leen en UTC para no correr un día). */
function useDates() {
  const t = useTranslations('gradebook.structure');
  const locale = useLocale();
  const fmt = new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'numeric', year: 'numeric', timeZone: 'UTC' });
  const day = (iso: string) => fmt.format(new Date(`${iso}T00:00:00Z`));
  return (from: string | null, to: string | null) => (from && to ? t('dates', { from: day(from), to: day(to) }) : from ? t('dateFrom', { from: day(from) }) : to ? t('dateTo', { to: day(to) }) : null);
}

function Weight({ weight, unweighted }: { weight: number | null; unweighted: boolean }) {
  const t = useTranslations('gradebook.structure');
  const locale = useLocale();
  if (weight === null) return null;
  return unweighted ? <Badge tone="warning" size="sm">{t('unweighted')}</Badge> : <span className="text-xs font-medium text-fg-default">{formatPercent(weight, locale)}</span>;
}

/** Bajo «Porcentajes»: la suma de los hijos (error si no es 100, Ruling 14 del frente) o, si solo tiene tareas al 0 %, un aviso que solo informa (Ruling 28). */
function SumLine({ c }: { c: StructureCategory }) {
  const t = useTranslations('gradebook.structure');
  const locale = useLocale();
  if (c.method !== 'PERCENT') return null;
  if (!hasWeightedChildren(c)) {
    return c.items.some((i) => i.source === 'ACTIVITY') ? <p className="text-xs text-fg-muted">{t('noWeighted')}</p> : null;
  }
  const sum = c.weightsSum ?? 0;
  const text = formatPercent(sum, locale);
  return sum === 100 ? <p className="text-xs text-fg-muted">{t('sumOk', { sum: text })}</p>
    : <p role="alert" className="text-xs font-medium text-status-danger-fg">{t('sumBad', { sum: text })}</p>;
}

function CategoryNode({ placed, root, canManage, onOpen, onPublish }: NodeProps & { placed: Placed }) {
  const t = useTranslations('gradebook.structure');
  const tg = useTranslations('gradebook');
  const dates = useDates();
  const c = placed.node;
  const by = closedBy(root, c.id);
  const closed = by !== null;
  const isRoot = c.kind === 'ROOT';
  const nameId = `gb-node-${c.id}`;
  const noteId = `gb-node-note-${c.id}`;
  const note = [c.locked ? t('lockedNote') : null, by === 'course' ? t('courseClosedNote') : by === 'block' ? t('closedNote') : null].filter(Boolean).join(' ') || null;
  // en la raíz, «Añadir categoría» deshabilitado por una plantilla fija se explica en el aviso del panel
  const describedBy = [note ? noteId : null, isRoot && lockedForAdd(c) ? LOCKED_NOTICE_ID : null].filter(Boolean).join(' ') || undefined;
  const meta = [t(`kind.${c.kind}`), t(`method.${c.method}`), dates(c.startsOn, c.endsOn)].filter(Boolean).join(' · ');
  const entries: Entry[] = [{ key: 'edit', label: t('edit'), disabled: c.locked || closed, onSelect: () => onOpen({ kind: 'category', mode: { edit: c.id } }) }];
  if (c.method === 'PERCENT' && percentChildren(c).length > 0) entries.push({ key: 'weights', label: t('weights'), disabled: closed, onSelect: () => onOpen({ kind: 'weights', parentId: c.id }) });
  // «Suma de puntos» solo tiene ítems y no se pasa de dos niveles: ahí ni se ofrece añadir categorías
  if (c.method === 'PERCENT' && placed.depth < MAX_DEPTH) {
    entries.push({ key: 'add-category', label: t('addCategory'), disabled: closed || lockedForAdd(c), onSelect: () => onOpen({ kind: 'category', mode: { create: c.id } }) });
  }
  entries.push({ key: 'add-item', label: t('addItem'), disabled: closed, onSelect: () => onOpen({ kind: 'item', mode: { create: c.id } }) });
  if (!isRoot) {
    entries.push(
      { key: 'move', label: t('move'), disabled: c.locked || closed, onSelect: () => onOpen({ kind: 'move', target: { type: 'category', id: c.id } }) },
      { key: 'delete', label: t('delete'), danger: true, disabled: c.locked || closed, onSelect: () => onOpen({ kind: 'delete', target: { type: 'category', id: c.id } }) },
    );
  }
  // Cerrar y reabrir (Ruling 41): las notas del curso en la raíz y cada bloque en el suyo; un bloque no cambia con el curso cerrado. Una
  // plantilla fija no lo impide (cerrar no cambia la estructura).
  const reopening = c.status === 'CLOSED';
  if (isRoot) {
    entries.push({ key: 'close', label: tg(reopening ? 'reopenCourse' : 'closeCourse'), onSelect: () => onOpen({ kind: 'close', category: null, mode: reopening ? 'reopen' : 'close' }) });
  } else if (c.kind === 'BLOCK') {
    entries.push({
      key: 'close', label: reopening ? t('reopenBlock') : tg('closeBlock'), disabled: root.status === 'CLOSED',
      onSelect: () => onOpen({ kind: 'close', category: { id: c.id, name: c.name }, mode: reopening ? 'reopen' : 'close' }),
    });
  }
  const hasContent = c.items.length > 0 || c.categories.length > 0;
  return (
    <li data-node-name={c.name} className="grid gap-3">
      <div role="group" aria-labelledby={nameId} className={nodeBox}>
        <div className="grid min-w-0 gap-2">
          <div className="flex flex-wrap items-center gap-3">
            <p id={nameId} className="font-medium text-fg-primary">{c.name}</p>
            <Weight weight={c.weight} unweighted={c.unweighted} />
            {c.status === 'CLOSED' ? <Badge size="sm">{tg('closed')}</Badge> : null}
            {c.locked ? <Badge tone="info" size="sm">{t('lockedBadge')}</Badge> : null}
          </div>
          <p className="text-xs text-fg-muted">{meta}</p>
          <SumLine c={c} />
          {note ? <p id={noteId} className="text-xs text-fg-muted">{note}</p> : null}
        </div>
        {canManage ? <NodeMenu nodeId={c.id} label={t('actionsOf', { name: c.name })} describedBy={describedBy} entries={entries} /> : null}
      </div>
      {hasContent ? (
        <ul aria-label={t('contentsOf', { name: c.name })} className="ml-4 grid gap-3 border-l border-border-subtle pl-4 sm:ml-6 sm:pl-6">
          {c.items.map((i) => <ItemNode key={itemKey(i)} item={i} closedBy={by} canManage={canManage} onOpen={onOpen} onPublish={onPublish} />)}
          {c.categories.map((k) => <CategoryNode key={k.id} placed={{ node: k, depth: placed.depth + 1, parent: c }} root={root} canManage={canManage} onOpen={onOpen} onPublish={onPublish} />)}
        </ul>
      ) : null}
    </li>
  );
}

function ItemNode({ item, closedBy: by, canManage, onOpen, onPublish }: Omit<NodeProps, 'root'> & { item: StructureItem; closedBy: ClosedBy }) {
  const t = useTranslations('gradebook.structure');
  const tg = useTranslations('gradebook');
  const locale = useLocale();
  const key = itemKey(item);
  const nameId = `gb-item-${key}`;
  const noteId = `gb-item-note-${key}`;
  const task = item.source === 'ACTIVITY';
  const closed = by !== null;
  const detail = item.source === 'QUALITATIVE' ? (item.labels ?? []).join(' · ') : item.maxPoints !== null ? tg('maxOf', { max: formatPoints(item.maxPoints, locale) }) : null;
  const visibility = task ? (item.live === false ? tg('notVisible') : null) : item.published ? tg('published') : tg('hidden');
  // una actividad se nombra por su tipo (tarea, cuestionario o paquete SCORM); un ítem del libro, por su origen
  const sourceLabel = task ? tg(activityLabelKey(item.kind)) : t(`source.${item.source}`);
  const entries: Entry[] = [];
  if (!task) {
    entries.push(
      { key: 'edit', label: t('edit'), disabled: closed, onSelect: () => onOpen({ kind: 'item', mode: { edit: key } }) },
      { key: 'publish', label: item.published ? t('hide') : t('publish'), disabled: closed, onSelect: () => onPublish(item) },
    );
  }
  entries.push({ key: 'move', label: t('move'), disabled: closed, onSelect: () => onOpen({ kind: 'move', target: { type: 'item', key } }) });
  if (!task) entries.push({ key: 'delete', label: t('delete'), danger: true, disabled: closed, onSelect: () => onOpen({ kind: 'delete', target: { type: 'item', key } }) });
  return (
    <li data-node-name={item.name}>
      <div role="group" aria-labelledby={nameId} className={nodeBox}>
        <div className="grid min-w-0 gap-2">
          <div className="flex flex-wrap items-center gap-3">
            <p id={nameId} className="text-sm font-medium text-fg-primary">{item.name}</p>
            <Weight weight={item.weight} unweighted={item.unweighted} />
          </div>
          <p className="text-xs text-fg-muted">{[sourceLabel, detail, visibility].filter(Boolean).join(' · ')}</p>
          {closed ? <p id={noteId} className="text-xs text-fg-muted">{t(by === 'course' ? 'courseClosedNote' : 'closedNote')}</p> : null}
        </div>
        {canManage ? <NodeMenu nodeId={key} label={t('actionsOf', { name: item.name })} describedBy={closed ? noteId : undefined} entries={entries} /> : null}
      </div>
    </li>
  );
}
