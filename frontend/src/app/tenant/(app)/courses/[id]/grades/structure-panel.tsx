'use client';
import { MoreHorizontal } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { ReadOnlyNotice } from '@/components/app/read-only-notice';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger, IconButton, Skeleton, useToast,
} from '@/components/ui';
import type { CourseDto } from '@/lib/api/types';
import { structureApi } from '@/lib/gradebook/api';
import { errorKey } from '@/lib/gradebook/errors';
import { formatPercent, formatPoints } from '@/lib/gradebook/format';
import { useGradebookStructure, useStructureWrite } from '@/lib/gradebook/hooks';
import { closedIn, flatten, hasWeightedChildren, itemKey, lockedForAdd, MAX_DEPTH, percentChildren, type Placed } from '@/lib/gradebook/tree';
import type { StructureCategory, StructureItem } from '@/lib/gradebook/types';
import { CategoryDialog } from './category-dialog';
import { CourseScaleForm } from './course-scale-form';
import { ItemDialog } from './item-dialog';
import { DeleteDialog, MoveDialog, type NodeRef } from './leave-dialogs';
import { useProblemText, WeightsEditor } from './weights-editor';

type Dialog =
  | { kind: 'category'; mode: { create: string } | { edit: string } }
  | { kind: 'item'; mode: { create: string } | { edit: string } }
  | { kind: 'weights'; parentId: string }
  | { kind: 'move' | 'delete'; target: NodeRef };

interface Entry { key: string; label: string; disabled?: boolean; danger?: boolean; onSelect: () => void }

/** Las acciones de un nodo, en un menú (nada se arrastra: mover también es un diálogo). La explicación de lo deshabilitado la describe. */
function NodeMenu({ label, describedBy, entries }: { label: string; describedBy?: string; entries: Entry[] }) {
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <IconButton label={label} variant="ghost" size="sm" aria-describedby={describedBy}><MoreHorizontal className="size-icon" aria-hidden strokeWidth={1.75} /></IconButton>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end">
        {entries.map((e) => <DropdownMenuItem key={e.key} disabled={e.disabled} tone={e.danger ? 'danger' : 'default'} onSelect={e.onSelect}>{e.label}</DropdownMenuItem>)}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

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
        {anyLocked ? <Alert tone="info">{t('lockedNotice')}</Alert> : null}
        {notice ? <Alert tone="warning" onDismiss={() => setNotice(null)} dismissLabel={tc('close')}>{notice}</Alert> : null}
        {structure.isError ? <Alert tone="danger">{tg(errorKey(structure.error) as 'errors.generic')}</Alert>
          : !root ? <div className="grid gap-4" aria-hidden><Skeleton className="h-16" /><Skeleton className="h-40" /></div>
            : (
              <ul aria-label={t('tree')} className="grid gap-4">
                <CategoryNode placed={{ node: root, depth: 0, parent: null }} root={root} canManage={canManage} onOpen={open} onPublish={publish} />
              </ul>
            )}
      </section>
      <CourseScaleForm courseId={courseId} canManage={canManage} />

      {dialog?.kind === 'category' ? <CategoryDialog courseId={courseId} mode={dialog.mode} open onOpenChange={close} onDone={done} /> : null}
      {dialog?.kind === 'item' ? <ItemDialog courseId={courseId} mode={dialog.mode} open onOpenChange={close} onDone={done} /> : null}
      {dialog?.kind === 'weights' ? <WeightsEditor courseId={courseId} parentId={dialog.parentId} open onOpenChange={close} onDone={done} /> : null}
      {dialog?.kind === 'move' ? <MoveDialog courseId={courseId} target={dialog.target} open onOpenChange={close} onDone={done} /> : null}
      {dialog?.kind === 'delete' ? <DeleteDialog courseId={courseId} target={dialog.target} open onOpenChange={close} onDone={done} /> : null}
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
  const closed = closedIn(root, c.id);
  const isRoot = c.kind === 'ROOT';
  const nameId = `gb-node-${c.id}`;
  const noteId = `gb-node-note-${c.id}`;
  const note = c.locked ? t('lockedNote') : closed ? t('closedNote') : null;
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
        {canManage ? <NodeMenu label={t('actionsOf', { name: c.name })} describedBy={note ? noteId : undefined} entries={entries} /> : null}
      </div>
      {hasContent ? (
        <ul aria-label={t('contentsOf', { name: c.name })} className="ml-4 grid gap-3 border-l border-border-subtle pl-4 sm:ml-6 sm:pl-6">
          {c.items.map((i) => <ItemNode key={itemKey(i)} item={i} closed={closed} canManage={canManage} onOpen={onOpen} onPublish={onPublish} />)}
          {c.categories.map((k) => <CategoryNode key={k.id} placed={{ node: k, depth: placed.depth + 1, parent: c }} root={root} canManage={canManage} onOpen={onOpen} onPublish={onPublish} />)}
        </ul>
      ) : null}
    </li>
  );
}

function ItemNode({ item, closed, canManage, onOpen, onPublish }: Omit<NodeProps, 'root'> & { item: StructureItem; closed: boolean }) {
  const t = useTranslations('gradebook.structure');
  const tg = useTranslations('gradebook');
  const locale = useLocale();
  const key = itemKey(item);
  const nameId = `gb-item-${key}`;
  const noteId = `gb-item-note-${key}`;
  const task = item.source === 'ACTIVITY';
  const detail = item.source === 'QUALITATIVE' ? (item.labels ?? []).join(' · ') : item.maxPoints !== null ? tg('maxOf', { max: formatPoints(item.maxPoints, locale) }) : null;
  const visibility = task ? (item.live === false ? tg('notVisible') : null) : item.published ? tg('published') : tg('hidden');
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
          <p className="text-xs text-fg-muted">{[t(`source.${item.source}`), detail, visibility].filter(Boolean).join(' · ')}</p>
          {closed ? <p id={noteId} className="text-xs text-fg-muted">{t('closedNote')}</p> : null}
        </div>
        {canManage ? <NodeMenu label={t('actionsOf', { name: item.name })} describedBy={closed ? noteId : undefined} entries={entries} /> : null}
      </div>
    </li>
  );
}
