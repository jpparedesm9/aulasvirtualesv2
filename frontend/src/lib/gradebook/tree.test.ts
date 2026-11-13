import { tree } from '@/app/tenant/(app)/courses/[id]/grades/fixtures';
import { afterLeaving, canHoldCategories, closedIn, findCategory, hasWeightedChildren, lockedForAdd, percentChildren, weightsPayload } from './tree';

describe('tree', () => {
  it('solo «Porcentajes», abierta, sin plantilla fija y por encima del segundo nivel admite categorías', () => {
    const { root } = tree();
    const at = (id: string) => canHoldCategories(root, findCategory(root, id)!);
    expect(at('root')).toBe(true);
    expect(at('b1')).toBe(true);
    expect(at('k1')).toBe(false);      // suma de puntos
    expect(at('b2')).toBe(false);      // suma y cerrado
    const deep = tree().root;
    deep.categories[0]!.categories[0]!.method = 'PERCENT';
    expect(canHoldCategories(deep, findCategory(deep, 'k1')!)).toBe(false);   // ya está en el segundo nivel
    const locked = tree({ locked: true }).root;
    expect(lockedForAdd(locked)).toBe(true);
    expect(canHoldCategories(locked, findCategory(locked, 'b1')!)).toBe(false);
  });

  it('cerrado se hereda de los antecesores', () => {
    const { root } = tree();
    expect(closedIn(root, 'b2')).toBe(true);
    expect(closedIn(root, 'k1')).toBe(false);
    root.status = 'CLOSED';
    expect(closedIn(root, 'k1')).toBe(true);
  });

  it('los cualitativos no reparten y una tarea al 0 % no es un hijo con porcentaje', () => {
    const { root } = tree();
    expect(percentChildren(findCategory(root, 'b1')!.node).map((c) => c.node.name)).toEqual(['Formativa', 'Sumativa']);
    expect(hasWeightedChildren(root)).toBe(true);
    const onlyTask = { ...root, categories: [] };
    expect(hasWeightedChildren(onlyTask)).toBe(false);
  });

  it('salir con porcentaje pide reparto solo si queda algo que repartir (Ruling 10)', () => {
    const { root } = tree();
    expect(afterLeaving(findCategory(root, 'b1')!.node, 'k1').needsWeights).toBe(true);
    expect(afterLeaving(findCategory(root, 'k1')!.node, 'm1').needsWeights).toBe(false);      // suma de puntos
    expect(afterLeaving(root, 'a3').needsWeights).toBe(false);                                // tarea al 0 %
    const onlyTasksLeft = { ...root, categories: [root.categories[0]!] };
    expect(afterLeaving(onlyTasksLeft, 'b1').needsWeights).toBe(false);                       // solo queda la tarea al 0 %
  });

  it('el reparto omite las tareas que quedan en 0', () => {
    const { root } = tree();
    expect(weightsPayload(percentChildren(root), { b1: 6000, b2: 4000, a3: 0 })).toEqual([{ id: 'b1', weight: 60 }, { id: 'b2', weight: 40 }]);
    expect(weightsPayload(percentChildren(root), { b1: 5000, b2: 4000, a3: 1000 })).toEqual([{ id: 'b1', weight: 50 }, { id: 'b2', weight: 40 }, { id: 'a3', weight: 10 }]);
  });

  it('una tarea con fila y porcentaje que pasa a 0 se manda siempre (si faltara, el servidor diría missing_child)', () => {
    const { root } = tree();
    root.items = [{ ...root.items[0]!, id: 'r3', virtual: false, weight: 30, unweighted: false }];
    root.categories[0]!.weight = 40;
    root.categories[1]!.weight = 30;
    expect(weightsPayload(percentChildren(root), { b1: 6000, b2: 4000, r3: 0 })).toEqual([{ id: 'b1', weight: 60 }, { id: 'b2', weight: 40 }, { id: 'r3', weight: 0 }]);
    // con fila pero ya al 0 %: puede faltar (Ruling 25)
    root.items = [{ ...root.items[0]!, weight: 0, unweighted: true }];
    expect(weightsPayload(percentChildren(root), { b1: 6000, b2: 4000, r3: 0 })).toEqual([{ id: 'b1', weight: 60 }, { id: 'b2', weight: 40 }]);
  });
});
