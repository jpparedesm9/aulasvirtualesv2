import type { CategoryDto } from '@/lib/api/types';

export interface TreeRow { category: CategoryDto; depth: number }

/** Aplana el árbol (hijas tras su madre, por orden y nombre); las huérfanas por ciclo o dato inconsistente cuelgan de la raíz. */
export function flattenTree(categories: CategoryDto[]): TreeRow[] {
  const byParent = new Map<string | null, CategoryDto[]>();
  const ids = new Set(categories.map((c) => c.id));
  for (const c of categories) {
    const key = c.parentId && ids.has(c.parentId) ? c.parentId : null;
    byParent.set(key, [...(byParent.get(key) ?? []), c]);
  }
  const rows: TreeRow[] = [];
  const seen = new Set<string>();
  const walk = (parent: string | null, depth: number) => {
    const children = [...(byParent.get(parent) ?? [])].sort((a, b) => a.sortOrder - b.sortOrder || a.name.localeCompare(b.name));
    for (const c of children) {
      if (seen.has(c.id)) continue;
      seen.add(c.id);
      rows.push({ category: c, depth });
      walk(c.id, depth + 1);
    }
  };
  walk(null, 0);
  return rows;
}

/** Id de la categoría y de todas sus descendientes (no pueden elegirse como nuevo padre). */
export function descendantIds(categories: CategoryDto[], id: string): Set<string> {
  const out = new Set<string>([id]);
  let grew = true;
  while (grew) {
    grew = false;
    for (const c of categories) if (c.parentId && out.has(c.parentId) && !out.has(c.id)) { out.add(c.id); grew = true; }
  }
  return out;
}
