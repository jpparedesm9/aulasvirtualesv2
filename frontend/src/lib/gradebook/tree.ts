import type { StructureCategory, StructureItem, WeightInput } from './types';

/**
 * File: gradebook/tree.ts
 *
 * Consultas sobre el árbol de la estructura del libro (las mismas reglas que `StructureService`): profundidad máxima 2 bajo la raíz, una
 * categoría «Suma de puntos» solo tiene ítems, los porcentajes de un padre «Porcentajes» suman 100,00 y una tarea al 0 % («sin
 * porcentaje») no cuenta como hijo con porcentaje (Rulings 11, 20 y 25).
 */

/**
 * Constant: MAX_DEPTH
 *
 * Profundidad máxima de categorías bajo la raíz.
 */
export const MAX_DEPTH = 2;

/**
 * Type: WeightedChild
 *
 * Un hijo que reparte el 100 % de un padre PERCENT: una categoría o un ítem con nota (los cualitativos no cuentan).
 */
export type WeightedChild = { kind: 'category'; node: StructureCategory } | { kind: 'item'; node: StructureItem };

/**
 * Function: itemKey
 *
 * Clave de un ítem: su fila o, para una tarea sin fila, la tarea (la que aceptan mover y los repartos).
 */
export const itemKey = (i: StructureItem): string => i.id ?? i.activityItemId ?? '';
export const childKey = (c: WeightedChild): string => (c.kind === 'category' ? c.node.id : itemKey(c.node));
export const childName = (c: WeightedChild): string => c.node.name;
export const childWeight = (c: WeightedChild): number => c.node.weight ?? 0;

/**
 * Interface: Placed
 *
 * Una categoría con su profundidad (raíz = 0) y su padre.
 */
export interface Placed { node: StructureCategory; depth: number; parent: StructureCategory | null }

/**
 * Function: flatten
 *
 * Todas las categorías en orden de lectura, con su profundidad (raíz = 0) y su padre.
 */
export function flatten(root: StructureCategory): Placed[] {
  const out: Placed[] = [];
  const walk = (node: StructureCategory, depth: number, parent: StructureCategory | null) => {
    out.push({ node, depth, parent });
    for (const k of node.categories) walk(k, depth + 1, node);
  };
  walk(root, 0, null);
  return out;
}

export const findCategory = (root: StructureCategory, id: string): Placed | null => flatten(root).find((p) => p.node.id === id) ?? null;

/**
 * Function: itemParent
 *
 * La categoría que contiene el ítem (por su clave).
 */
export function itemParent(root: StructureCategory, key: string): StructureCategory | null {
  return flatten(root).find((p) => p.node.items.some((i) => itemKey(i) === key))?.node ?? null;
}

export function findItem(root: StructureCategory, key: string): StructureItem | null {
  return itemParent(root, key)?.items.find((i) => itemKey(i) === key) ?? null;
}

/**
 * Function: heightOf
 *
 * Niveles de categorías por debajo de `c` (0 si no tiene).
 */
export const heightOf = (c: StructureCategory): number => c.categories.reduce((h, k) => Math.max(h, 1 + heightOf(k)), 0);

/**
 * Function: closedIn
 *
 * ¿Está cerrada la categoría o alguna de sus antecesoras? (bloque cerrado o notas del curso cerradas).
 */
export function closedIn(root: StructureCategory, id: string): boolean {
  const byId = new Map(flatten(root).map((p) => [p.node.id, p]));
  for (let p = byId.get(id); p; p = p.parent ? byId.get(p.parent.id) : undefined) if (p.node.status === 'CLOSED') return true;
  return false;
}

/**
 * Function: lockedForAdd
 *
 * Con una plantilla fija no se añaden categorías dentro de sus bloques ni junto a ellos en la raíz.
 */
export const lockedForAdd = (parent: StructureCategory): boolean => parent.locked || (parent.kind === 'ROOT' && parent.categories.some((k) => k.locked));

/**
 * Function: canHoldCategories
 *
 * ¿Se puede añadir una categoría dentro? Solo bajo «Porcentajes», sin pasar de dos niveles, abierta y fuera de una plantilla fija.
 */
export const canHoldCategories = (root: StructureCategory, p: Placed): boolean =>
  p.node.method === 'PERCENT' && p.depth < MAX_DEPTH && !closedIn(root, p.node.id) && !lockedForAdd(p.node);

/**
 * Function: percentChildren
 *
 * Los hijos de una categoría que reparten su 100 %: sus subcategorías y sus ítems, salvo los cualitativos.
 */
export function percentChildren(c: StructureCategory): WeightedChild[] {
  return [
    ...c.categories.map((node): WeightedChild => ({ kind: 'category', node })),
    ...c.items.filter((i) => i.source !== 'QUALITATIVE').map((node): WeightedChild => ({ kind: 'item', node })),
  ];
}

/**
 * Function: isUnweightedTask
 *
 * Tarea al 0 % «sin porcentaje»: puede faltar en un reparto y un padre que solo tiene estas no tiene nada que sumar (Ruling 25).
 */
export const isUnweightedTask = (c: WeightedChild): boolean => c.kind === 'item' && c.node.source === 'ACTIVITY' && childWeight(c) === 0;

/**
 * Function: hasWeightedChildren
 *
 * ¿Tiene hijos que deban repartir el 100 %? (si no, la suma no aplica).
 */
export const hasWeightedChildren = (c: StructureCategory): boolean => percentChildren(c).some((k) => !isUnweightedTask(k));

/**
 * Function: afterLeaving
 *
 * Los hijos que quedan en el padre de origen cuando sale `leavingKey` y si hay que repartir de nuevo (Ruling 10): solo si el que sale
 * tiene porcentaje y queda algún hijo que no sea una tarea al 0 %.
 */
export function afterLeaving(source: StructureCategory | null, leavingKey: string): { remaining: WeightedChild[]; needsWeights: boolean } {
  if (!source || source.method !== 'PERCENT') return { remaining: [], needsWeights: false };
  const all = percentChildren(source);
  const leaving = all.find((k) => childKey(k) === leavingKey);
  const remaining = all.filter((k) => childKey(k) !== leavingKey);
  const needsWeights = !!leaving && childWeight(leaving) > 0 && remaining.some((k) => !isUnweightedTask(k));
  return { remaining, needsWeights };
}

/**
 * Function: omittableTask
 *
 * Una tarea que puede faltar en un reparto que la deja en 0: la que no tiene fila (mandarla le crearía una) o la que ya está al 0 %
 * (Ruling 25, igual que `unweightedTask` del servidor). Una tarea con fila y porcentaje que pasa a 0 se manda siempre: si faltara, el
 * servidor respondería `missing_child`.
 */
export const omittableTask = (c: WeightedChild): boolean => c.kind === 'item' && c.node.source === 'ACTIVITY' && (c.node.id === null || childWeight(c) === 0);

/**
 * Function: weightsPayload
 *
 * Un reparto: cada hijo con su porcentaje en centésimas, salvo las tareas que pueden faltar y quedan en 0 (<omittableTask>). Los
 * porcentajes del resultado van en unidades (`cents / 100`).
 */
export function weightsPayload(children: WeightedChild[], cents: Record<string, number>): WeightInput[] {
  const out: WeightInput[] = [];
  for (const c of children) {
    const value = cents[childKey(c)] ?? 0;
    if (value === 0 && omittableTask(c)) continue;
    out.push({ id: childKey(c), weight: value / 100 });
  }
  return out;
}
