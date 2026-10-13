import type { LucideIcon } from 'lucide-react';

/** `also`: otras rutas que cuentan como esta entrada (páginas hijas que no cuelgan de `href`, p. ej. /console/settings/ai de «IA»). */
export interface NavItemDef { href: string; label: string; icon: LucideIcon; pill?: string; dot?: boolean; exact?: boolean; also?: string[] }
/** Agrupador plegable dentro de una sección (p. ej. Administración › Personas). Con un solo ítem se pinta como ese ítem, sin agrupador. */
export interface NavGroup { id: string; label: string; icon: LucideIcon; items: NavItemDef[] }
export type NavEntry = NavItemDef | NavGroup;
/**
 * Sección del menú. Con `collapsible` su título es un botón que la pliega (requiere `id`): empieza plegada salvo que contenga la página
 * actual o tenga `defaultOpen`, y lo que el usuario elige se recuerda en el navegador.
 */
export interface NavSection { id?: string; label?: string; items: NavEntry[]; collapsible?: boolean; defaultOpen?: boolean }

export const isGroup = (e: NavEntry): e is NavGroup => 'items' in e;

export function isActive(href: string, currentPath: string, exact?: boolean): boolean {
  return exact ? currentPath === href : currentPath === href || currentPath.startsWith(`${href}/`);
}

/** ¿La entrada es la página actual? (su ruta o cualquiera de `also`). */
export function itemActive(item: NavItemDef, currentPath: string): boolean {
  return isActive(item.href, currentPath, item.exact) || (item.also ?? []).some((p) => isActive(p, currentPath));
}

/** Ítems hoja de una lista de entradas (los de los grupos, en orden). */
export function navLeaves(entries: readonly NavEntry[]): NavItemDef[] {
  return entries.flatMap((e) => (isGroup(e) ? e.items : [e]));
}

/** ¿Alguna hoja de estas entradas es la página actual? */
export function containsActive(entries: readonly NavEntry[], currentPath: string): boolean {
  return navLeaves(entries).some((i) => itemActive(i, currentPath));
}

/** Construye un grupo solo si tiene ítems; con uno solo devuelve el ítem (un agrupador de un elemento es un clic de más). */
export function group(id: string, label: string, icon: LucideIcon, items: NavItemDef[]): NavEntry[] {
  if (items.length === 0) return [];
  if (items.length === 1) return [items[0]!];
  return [{ id, label, icon, items }];
}
