import type { CourseMaterialDto, ItemBlock, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { BLOCKS, groupByBlock, isLockedSection } from './blocks';

export function moveInArray<T>(list: readonly T[], from: number, to: number): T[] {
  const next = list.slice();
  if (from < 0 || from >= next.length) return next;
  const [moved] = next.splice(from, 1);
  next.splice(Math.max(0, Math.min(to, next.length)), 0, moved as T);
  return next;
}

export interface FlatItem { item: MaterialItemDto; section: MaterialSectionDto }

/** Orden de lectura del visor (anterior/siguiente): el del índice, es decir por apartado (BLOCKS) y luego por posición. Salta solo las unidades bloqueadas que se anuncian (los borradores del editor se quedan). */
export function flattenItems(sections: readonly MaterialSectionDto[]): FlatItem[] {
  return sections.flatMap((section) => (isLockedSection(section) ? [] : (() => { const groups = groupByBlock(section.items); return BLOCKS.flatMap((b) => groups[b].map((item) => ({ item, section }))); })()));
}

/** Minúsculas y sin acentos, para buscar texto. */
export const fold = (s: string) => s.normalize('NFD').replace(/\p{Diacritic}/gu, '').toLowerCase();

/** Sección cuyo título coincide: entera; si no, solo sus ítems que coinciden. Sin coincidencias: fuera. */
export function filterByTitle(sections: readonly MaterialSectionDto[], query: string): MaterialSectionDto[] {
  const q = fold(query.trim());
  if (!q) return sections.slice();
  return sections.flatMap((s) => {
    if (fold(s.title).includes(q)) return [s];
    const items = s.items.filter((i) => fold(i.title).includes(q));
    return items.length ? [{ ...s, items }] : [];
  });
}

const renumber = <T extends { position: number }>(xs: T[]): T[] => xs.map((x, i) => (x.position === i ? x : { ...x, position: i }));

export function applySectionMove(m: CourseMaterialDto, sectionId: string, to: number): CourseMaterialDto {
  const from = m.sections.findIndex((s) => s.id === sectionId);
  if (from < 0) return m;
  return { ...m, sections: renumber(moveInArray(m.sections, from, to)) };
}

/** Movimiento optimista de un ítem; con `block`, el ítem pasa además a ese apartado. */
export function applyItemMove(m: CourseMaterialDto, itemId: string, toSectionId: string, to: number, block?: ItemBlock): CourseMaterialDto {
  const source = m.sections.find((s) => s.items.some((i) => i.id === itemId));
  const item = source?.items.find((i) => i.id === itemId);
  if (!source || !item || !m.sections.some((s) => s.id === toSectionId)) return m;
  return {
    ...m,
    sections: m.sections.map((s) => {
      if (s.id !== toSectionId && s.id !== source.id) return s;
      const items = s.items.filter((i) => i.id !== itemId);
      if (s.id === toSectionId) items.splice(Math.max(0, Math.min(to, items.length)), 0, { ...item, sectionId: toSectionId, block: block ?? item.block });
      return { ...s, items: renumber(items) };
    }),
  };
}
