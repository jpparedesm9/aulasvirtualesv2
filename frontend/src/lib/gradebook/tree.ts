import type { StructureCategory, StructureItem, WeightInput } from './types';

/**
 * File: gradebook/tree.ts
 *
 * Queries over the gradebook structure tree (the same rules as `StructureService`): maximum depth 2 under the root, a
 * «Suma de puntos» category only has items, the percentages of a «Porcentajes» parent add up to 100,00 and a task at 0 % («sin
 * porcentaje») does not count as a child with a percentage (Rulings 11, 20 and 25).
 */

/**
 * Constant: MAX_DEPTH
 *
 * Maximum depth of categories under the root.
 */
export const MAX_DEPTH = 2;

/**
 * Type: WeightedChild
 *
 * A child that shares the 100 % of a PERCENT parent: a category or a graded item (qualitative ones do not count).
 */
export type WeightedChild = { kind: 'category'; node: StructureCategory } | { kind: 'item'; node: StructureItem };

/**
 * Function: itemKey
 *
 * Key of an item: its row or, for a task without a row, the task (the one that moves and the distributions accept).
 */
export const itemKey = (i: StructureItem): string => i.id ?? i.activityItemId ?? '';
export const childKey = (c: WeightedChild): string => (c.kind === 'category' ? c.node.id : itemKey(c.node));
export const childName = (c: WeightedChild): string => c.node.name;
export const childWeight = (c: WeightedChild): number => c.node.weight ?? 0;

/**
 * Interface: Placed
 *
 * A category with its depth (root = 0) and its parent.
 */
export interface Placed { node: StructureCategory; depth: number; parent: StructureCategory | null }

/**
 * Function: flatten
 *
 * All categories in reading order, with their depth (root = 0) and their parent.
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
 * The category that contains the item (by its key).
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
 * Levels of categories below `c` (0 if it has none).
 */
export const heightOf = (c: StructureCategory): number => c.categories.reduce((h, k) => Math.max(h, 1 + heightOf(k)), 0);

/**
 * Function: closedIn
 *
 * Is the category or any of its ancestors closed? (closed block or closed course grades).
 */
export function closedIn(root: StructureCategory, id: string): boolean {
  const byId = new Map(flatten(root).map((p) => [p.node.id, p]));
  for (let p = byId.get(id); p; p = p.parent ? byId.get(p.parent.id) : undefined) if (p.node.status === 'CLOSED') return true;
  return false;
}

/**
 * Function: lockedForAdd
 *
 * With a fixed template, categories are not added inside its blocks or next to them at the root.
 */
export const lockedForAdd = (parent: StructureCategory): boolean => parent.locked || (parent.kind === 'ROOT' && parent.categories.some((k) => k.locked));

/**
 * Function: canHoldCategories
 *
 * Can a category be added inside? Only under «Porcentajes», without exceeding two levels, open and outside a fixed template.
 */
export const canHoldCategories = (root: StructureCategory, p: Placed): boolean =>
  p.node.method === 'PERCENT' && p.depth < MAX_DEPTH && !closedIn(root, p.node.id) && !lockedForAdd(p.node);

/**
 * Function: percentChildren
 *
 * The children of a category that share its 100 %: its subcategories and its items, except the qualitative ones.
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
 * Task at 0 % «sin porcentaje»: it may be missing from a distribution and a parent that only has these has nothing to add (Ruling 25).
 */
export const isUnweightedTask = (c: WeightedChild): boolean => c.kind === 'item' && c.node.source === 'ACTIVITY' && childWeight(c) === 0;

/**
 * Function: hasWeightedChildren
 *
 * Does it have children that must share the 100 %? (if not, the sum does not apply).
 */
export const hasWeightedChildren = (c: StructureCategory): boolean => percentChildren(c).some((k) => !isUnweightedTask(k));

/**
 * Function: afterLeaving
 *
 * The children that remain in the origin parent when `leavingKey` leaves and whether a new distribution is needed (Ruling 10): only if the one leaving
 * has a percentage and some child that is not a task at 0 % remains.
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
 * A task that may be missing from a distribution that leaves it at 0: the one with no row (sending it would create one) or the one already at 0 %
 * (Ruling 25, same as the server's `unweightedTask`). A task with a row and a percentage that goes to 0 is always sent: if it were missing, the
 * server would answer `missing_child`.
 */
export const omittableTask = (c: WeightedChild): boolean => c.kind === 'item' && c.node.source === 'ACTIVITY' && (c.node.id === null || childWeight(c) === 0);

/**
 * Function: weightsPayload
 *
 * A distribution: each child with its percentage in hundredths, except the tasks that may be missing and stay at 0 (<omittableTask>). The
 * percentages of the result are in units (`cents / 100`).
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
