import type { CourseProgress } from '@/lib/progress/types';
import type { FlatItem } from './outline';

export type ItemState = 'done' | 'inProgress' | 'pending';

/** Estado de un ítem para el estudiante; sin seguimiento (docente, sin matrícula) todo es pendiente. */
export function itemState(itemId: string, progress: CourseProgress | undefined): ItemState {
  const p = progress?.tracked ? progress.items.find((i) => i.itemId === itemId) : undefined;
  if (!p) return 'pending';
  if (p.completed) return 'done';
  return p.position > 0 ? 'inProgress' : 'pending';
}

const enc = encodeURIComponent;

/** Página de una unidad del curso; con `preview`, la vista de estudiante de quien edita (`?preview=1`). */
export const unitHref = (courseId: string, sectionId: string, opts: { preview?: boolean } = {}) =>
  `/courses/${enc(courseId)}/units/${enc(sectionId)}${opts.preview ? '?preview=1' : ''}`;

/** Dónde «Continuar»: primer ítem en curso, si no el primer pendiente, si todo está hecho el primero. */
export function continueTarget(flat: readonly FlatItem[], progress: CourseProgress | undefined): FlatItem | undefined {
  if (flat.length === 0) return undefined;
  if (!progress?.tracked) return flat[0];
  return flat.find((f) => itemState(f.item.id, progress) === 'inProgress')
    ?? flat.find((f) => itemState(f.item.id, progress) === 'pending')
    ?? flat[0];
}

export function learnHref(courseId: string, opts: { item?: string | null; t?: string | null; preview?: boolean } = {}): string {
  const q = new URLSearchParams();
  if (opts.item) q.set('item', opts.item);
  if (opts.item && opts.t) q.set('t', opts.t);
  if (opts.preview) q.set('preview', '1');
  const qs = q.toString();
  return `/courses/${encodeURIComponent(courseId)}/learn${qs ? `?${qs}` : ''}`;
}

/** Un parámetro de búsqueda repetido (`?item=a&item=b`) llega como lista: se toma el primero. */
export function firstParam(v: string | string[] | undefined): string | undefined {
  return Array.isArray(v) ? v[0] : v;
}

/** Enlaces antiguos `/courses/{id}?item=…` (p. ej. de una notificación): el estudiante va al aula; quien edita se queda donde estaba. */
export function classroomRedirect(courseId: string, search: { item?: string; t?: string }, canEdit: boolean): string | null {
  if (canEdit || !search.item) return null;
  return learnHref(courseId, { item: search.item, t: search.t });
}
