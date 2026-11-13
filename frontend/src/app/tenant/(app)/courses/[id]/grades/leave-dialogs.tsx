'use client';
import { useTranslations } from 'next-intl';
import { useId, useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Skeleton, useToast } from '@/components/ui';
import { inputClassName } from '@/components/ui/input';
import { isApiError } from '@/lib/api/problem';
import { structureApi } from '@/lib/gradebook/api';
import { fieldProblems, isConflict } from '@/lib/gradebook/errors';
import { useGradebookStructure, useStructureWrite } from '@/lib/gradebook/hooks';
import { afterLeaving, closedIn, findCategory, findItem, flatten, heightOf, itemKey, itemParent, lockedForAdd, MAX_DEPTH, type Placed } from '@/lib/gradebook/tree';
import type { StructureCategory, StructureView } from '@/lib/gradebook/types';
import { cn } from '@/lib/utils/cn';
import { useProblemText, useWeightDraft, WeightsFields } from './weights-editor';

/** Lo que se mueve o se borra: una categoría (por su id) o un ítem (por su fila o, si es una tarea sin fila, la tarea). */
export type NodeRef = { type: 'category'; id: string } | { type: 'item'; key: string };

interface Leaving { name: string; source: StructureCategory | null; key: string; category: Placed | null }

function leaving(view: StructureView | undefined, target: NodeRef): Leaving | null {
  if (!view) return null;
  if (target.type === 'category') {
    const placed = findCategory(view.root, target.id);
    return placed ? { name: placed.node.name, source: placed.parent, key: placed.node.id, category: placed } : null;
  }
  const item = findItem(view.root, target.key);
  return item ? { name: item.name, source: itemParent(view.root, target.key), key: itemKey(item), category: null } : null;
}

const subtreeIds = (c: StructureCategory): string[] => [c.id, ...c.categories.flatMap(subtreeIds)];

/**
 * Los destinos válidos (mismas reglas que el servidor): abiertos y distintos del padre actual; para una categoría además «Porcentajes», sin
 * entrar en sí misma, sin pasar de dos niveles, fuera de una plantilla fija y, si es un bloque, solo la raíz.
 */
function destinations(view: StructureView, what: Leaving): Placed[] {
  const all = flatten(view.root).filter((p) => p.node.id !== what.source?.id && !closedIn(view.root, p.node.id));
  if (!what.category) return all;
  const c = what.category.node;
  const inside = new Set(subtreeIds(c));
  return all.filter((p) => p.node.method === 'PERCENT' && !inside.has(p.node.id) && p.depth + 1 + heightOf(c) <= MAX_DEPTH && !lockedForAdd(p.node)
    && (c.kind !== 'BLOCK' || p.node.kind === 'ROOT'));
}

/** «Trimestre 1 › Formativa»; la raíz, «Matemática (raíz)». */
function pathLabel(view: StructureView, p: Placed, rootLabel: (name: string) => string): string {
  if (p.node.kind === 'ROOT') return rootLabel(p.node.name);
  const names: string[] = [];
  const byId = new Map(flatten(view.root).map((x) => [x.node.id, x]));
  for (let x: Placed | undefined = p; x && x.node.kind !== 'ROOT'; x = x.parent ? byId.get(x.parent.id) : undefined) names.unshift(x.node.name);
  return names.join(' › ');
}

type Props = { courseId: string; target: NodeRef; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void };

/**
 * Reparto nuevo del padre de origen cuando sale un hijo con porcentaje (Ruling 10): se pide en el mismo diálogo, con la suma en vivo, y va
 * en la misma petición. Un hijo al 0 % sale libremente.
 */
function useSourceWeights(what: Leaving | null) {
  const { remaining, needsWeights } = afterLeaving(what?.source ?? null, what?.key ?? '');
  const draft = useWeightDraft(remaining);
  return { remaining, needsWeights, draft, payload: needsWeights ? draft.payload() : undefined, blocked: needsWeights && !draft.valid };
}

function SourceWeights({ what, weights, idPrefix }: { what: Leaving; weights: ReturnType<typeof useSourceWeights>; idPrefix: string }) {
  const t = useTranslations('gradebook.structure');
  if (!weights.needsWeights || !what.source) return null;
  return (
    <section className="grid gap-5" aria-labelledby={`${idPrefix}-title`}>
      <p id={`${idPrefix}-title`} className="text-sm font-medium text-fg-default">{t('sourceMustSum', { name: what.source.name })}</p>
      <WeightsFields items={weights.remaining} draft={weights.draft} idPrefix={idPrefix} />
    </section>
  );
}

/** Mover una categoría o un ítem a otro lugar del árbol (por diálogo, sin arrastrar). Las categorías mandan su versión (Ruling 14). */
export function MoveDialog({ courseId, target, open, onOpenChange, onDone }: Props) {
  const t = useTranslations('gradebook.structure');
  const tg = useTranslations('gradebook');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const structure = useGradebookStructure(courseId);
  const what = leaving(structure.data, target);
  const options = structure.data && what ? destinations(structure.data, what) : [];
  const [chosen, setChosen] = useState<string | null>(null);
  // si tras volver a leer el destino elegido ya no vale, se vuelve al primero válido
  const destination = chosen && options.some((p) => p.node.id === chosen) ? chosen : options[0]?.node.id ?? '';
  const weights = useSourceWeights(what);
  const write = useStructureWrite(courseId);
  const problemText = useProblemText();
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!what || !destination || weights.blocked) return;
    setError(null);
    const sourceWeights = weights.payload ? { sourceWeights: weights.payload } : {};
    try {
      await write.mutateAsync(() => (what.category
        ? structureApi.moveCategory(courseId, what.key, { parentId: destination, version: what.category.node.version, ...sourceWeights })
        : structureApi.moveItem(courseId, what.key, { categoryId: destination, ...sourceWeights })));
      toast({ title: t('moved', { name: what.name }), tone: 'success' });
      onDone();
      onOpenChange(false);
    } catch (err) {
      setError(isConflict(err) ? tg('blockConflict', { name: what.name }) : problemText.ofError(err));
      if (isConflict(err) || fieldProblems(err).length > 0) void structure.refetch();
    }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={what ? t('moveTitle', { name: what.name }) : tc('loading')} closeLabel={tc('close')} size="lg">
        {!what || !structure.data ? <Skeleton className="h-32" aria-hidden /> : (
          <form onSubmit={submit} noValidate className="grid gap-7">
            {error ? <Alert tone="danger">{error}</Alert> : null}
            {options.length === 0 ? <p className="text-sm text-fg-muted">{t('noTargets')}</p> : (
              <Field htmlFor={`${uid}-to`} label={t('moveTo')}>
                <select id={`${uid}-to`} value={destination} className={cn(inputClassName, 'pr-5')} onChange={(e) => setChosen(e.target.value)}>
                  {options.map((p) => <option key={p.node.id} value={p.node.id}>{pathLabel(structure.data!, p, (name) => t('rootOption', { name }))}</option>)}
                </select>
              </Field>
            )}
            <SourceWeights what={what} weights={weights} idPrefix={`${uid}-w`} />
            <DialogFooter className="mt-0">
              <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
              <Button type="submit" loading={write.isPending} disabled={!destination || weights.blocked}>{t('moveSubmit')}</Button>
            </DialogFooter>
          </form>
        )}
      </DialogContent>
    </Dialog>
  );
}

/**
 * Eliminar una categoría (con su subárbol; las tareas vuelven a su lugar por fecha) o un ítem manual o cualitativo (con sus notas; el
 * historial las conserva). Una categoría con notas o fotos de cierre no se borra (409, se explica).
 */
export function DeleteDialog({ courseId, target, open, onOpenChange, onDone }: Props) {
  const t = useTranslations('gradebook.structure');
  const tg = useTranslations('gradebook');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const uid = useId();
  const structure = useGradebookStructure(courseId);
  const what = leaving(structure.data, target);
  const weights = useSourceWeights(what);
  const write = useStructureWrite(courseId);
  const problemText = useProblemText();
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!what || weights.blocked) return;
    setError(null);
    const leave = weights.payload ? { weights: weights.payload } : {};
    try {
      await write.mutateAsync(() => (what.category
        ? structureApi.deleteCategory(courseId, what.key, { version: what.category.node.version, ...leave })
        : structureApi.deleteItem(courseId, what.key, leave)));
      toast({ title: t('deleted', { name: what.name }), tone: 'success' });
      onDone();
      onOpenChange(false);
    } catch (err) {
      setError(isConflict(err) ? tg('blockConflict', { name: what.name })
        : isApiError(err) && err.code === 'GRADEBOOK_CATEGORY_IN_USE' ? t('inUse') : problemText.ofError(err));
      if (isConflict(err) || fieldProblems(err).length > 0) void structure.refetch();
    }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={what ? t('deleteTitle', { name: what.name }) : tc('loading')} description={what ? t(what.category ? 'deleteCategoryBody' : 'deleteItemBody') : undefined} closeLabel={tc('close')} size="lg">
        {!what ? <Skeleton className="h-24" aria-hidden /> : (
          <form onSubmit={submit} noValidate className="grid gap-7">
            {error ? <Alert tone="danger">{error}</Alert> : null}
            <SourceWeights what={what} weights={weights} idPrefix={`${uid}-w`} />
            <DialogFooter className="mt-0">
              <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
              <Button type="submit" variant="danger" loading={write.isPending} disabled={weights.blocked}>{t('deleteSubmit')}</Button>
            </DialogFooter>
          </form>
        )}
      </DialogContent>
    </Dialog>
  );
}
