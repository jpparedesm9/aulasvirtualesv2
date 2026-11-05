import { BookOpen, CircleCheck, Lightbulb, Play, Users, type LucideIcon } from 'lucide-react';
import type { ItemBlock, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { Cover } from '@/lib/courses/cover';

/** Apartados de una unidad, en el orden en que se muestran. */
export const BLOCKS: readonly ItemBlock[] = ['RESOURCES', 'ACTIVITIES', 'ASSESSMENT', 'PROJECT', 'LIVE'];

/** Icono, color de cabecera y clave de copia (namespace `units`) de cada apartado. */
export const BLOCK_META: Record<ItemBlock, { icon: LucideIcon; cover: Cover; labelKey: `block.${ItemBlock}` }> = {
  RESOURCES: { icon: BookOpen, cover: 'iris', labelKey: 'block.RESOURCES' },
  ACTIVITIES: { icon: Lightbulb, cover: 'sunset', labelKey: 'block.ACTIVITIES' },
  ASSESSMENT: { icon: CircleCheck, cover: 'sky', labelKey: 'block.ASSESSMENT' },
  PROJECT: { icon: Users, cover: 'leaf', labelKey: 'block.PROJECT' },
  LIVE: { icon: Play, cover: 'coral', labelKey: 'block.LIVE' },
};

/** Ítems por apartado (siempre las cinco claves, en orden), conservando el orden de la sección dentro de cada uno. */
export function groupByBlock(items: readonly MaterialItemDto[]): Record<ItemBlock, MaterialItemDto[]> {
  const groups = Object.fromEntries(BLOCKS.map((b) => [b, [] as MaterialItemDto[]])) as Record<ItemBlock, MaterialItemDto[]>;
  for (const item of items) groups[item.block].push(item);
  return groups;
}

/**
 * Traduce «posición `indexInBlock` dentro del apartado» a la posición absoluta en la sección que espera `POST …/items/{id}/move`.
 * Las listas se calculan sin el ítem que se mueve. Más allá del final del apartado ⇒ justo tras su último ítem; apartado vacío ⇒ final de la sección.
 */
export function toSectionPosition(section: MaterialSectionDto, itemId: string, block: ItemBlock, indexInBlock: number): number {
  const rest = section.items.filter((i) => i.id !== itemId);
  const inBlock = rest.filter((i) => i.block === block);
  if (indexInBlock < inBlock.length) return rest.indexOf(inBlock[Math.max(0, indexInBlock)]!);
  if (inBlock.length === 0) return rest.length;
  return rest.indexOf(inBlock[inBlock.length - 1]!) + 1;
}

/** Número de la unidad para mostrar (desde 1). */
export const unitNumber = (s: Pick<MaterialSectionDto, 'position'>) => s.position + 1;

const GENERIC_TITLE = /^(unidad|secci[oó]n)\s+\d+$/i;

/**
 * Título y antetítulo de una unidad. Un título genérico («Unidad 3», «Sección 3») se reemplaza por «Unidad N» sin antetítulo;
 * un título propio se conserva con «Unidad N» encima. `t` = `useTranslations('units')`.
 */
export function unitTitle(s: Pick<MaterialSectionDto, 'title' | 'position'>, t: (key: string, values?: Record<string, string | number>) => string): { heading: string; overline: string | null } {
  const n = unitNumber(s);
  if (GENERIC_TITLE.test(s.title.trim())) return { heading: t('unitN', { n }), overline: null };
  return { heading: s.title, overline: t('unitN', { n }) };
}

/** Unidad programada que el estudiante ve solo como bloqueada (marcador sin ítems). */
export const isLockedSection = (s: MaterialSectionDto) => !s.visibleToStudents && s.status === 'SCHEDULED';
