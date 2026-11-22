import { normalizePoints } from '@/lib/assignment/rules';
import type { QuestionType, SlotInput, SlotView } from './types';

/**
 * File: quiz/structure.ts
 *
 * Edición de la estructura de un cuestionario (casillas, puntos y páginas) en el navegador, con funciones puras sobre <DraftSlot>.
 */

/**
 * Constants: MAX_SLOTS, MAX_SLOT_POINTS
 *
 * Mismos topes que el servidor (`StructureService`): hasta 200 casillas; cada una puntúa (0, 100] con 2 decimales (una descripción fija, 0).
 */
export const MAX_SLOTS = 200;
export const MAX_SLOT_POINTS = 100;

/**
 * Interface: DraftSlot
 *
 * Una casilla mientras se edita: los puntos tal como se escriben y si empieza una página nueva (la primera nunca).
 */
export interface DraftSlot {
  key: string;
  questionId: string | null; questionName: string | null; questionType: QuestionType | null; archived: boolean;
  randomCategoryId: string | null; categoryName: string | null;
  points: string; newPage: boolean;
}

let seq = 0;
const nextKey = () => `new-${++seq}`;

/**
 * Function: draftFrom
 *
 * Borrador editable a partir de las casillas guardadas; una casilla abre página si su página difiere de la de la anterior.
 */
export function draftFrom(slots: SlotView[]): DraftSlot[] {
  return slots.map((s, i) => ({
    key: s.id, questionId: s.questionId, questionName: s.questionName, questionType: s.questionType, archived: s.archived,
    randomCategoryId: s.randomCategoryId, categoryName: s.categoryName, points: String(s.points), newPage: i > 0 && s.page !== slots[i - 1]!.page,
  }));
}

/**
 * Function: fixedSlot
 *
 * Casilla fija con una pregunta del banco; una descripción no puntúa.
 */
export function fixedSlot(q: { id: string; name: string; type: QuestionType; defaultPoints: number }): DraftSlot {
  return {
    key: nextKey(), questionId: q.id, questionName: q.name, questionType: q.type, archived: false, randomCategoryId: null, categoryName: null,
    points: q.type === 'DESCRIPTION' ? '0' : String(q.defaultPoints), newPage: false,
  };
}

/**
 * Function: randomSlots
 *
 * `count` casillas al azar de una categoría, con `points` cada una.
 */
export function randomSlots(category: { id: string; name: string }, count: number, points: string): DraftSlot[] {
  return Array.from({ length: count }, () => ({
    key: nextKey(), questionId: null, questionName: null, questionType: null, archived: false, randomCategoryId: category.id, categoryName: category.name,
    points, newPage: false,
  }));
}

export const isDescription = (s: DraftSlot) => s.questionType === 'DESCRIPTION';

/**
 * Function: slotPoints
 *
 * Los puntos de una casilla (0 si es una descripción), o `null` si no valen: deben ser mayores que 0 y no superar <MAX_SLOT_POINTS>.
 */
export function slotPoints(s: DraftSlot): number | null {
  if (isDescription(s)) return 0;
  const p = normalizePoints(s.points);
  return p !== null && p > 0 && p <= MAX_SLOT_POINTS ? p : null;
}

/**
 * Function: totalPoints
 *
 * Suma de los puntos válidos, sin errores de coma flotante (en centésimas).
 */
export function totalPoints(slots: DraftSlot[]): number {
  return slots.reduce((sum, s) => sum + Math.round((slotPoints(s) ?? 0) * 100), 0) / 100;
}

/**
 * Function: pagesOf
 *
 * La página de cada casilla (desde 1).
 */
export function pagesOf(slots: DraftSlot[]): number[] {
  let page = 1;
  return slots.map((s, i) => (i > 0 && s.newPage ? ++page : page));
}

/**
 * Function: invalidSlots
 *
 * Índices de las casillas con puntos fuera de rango.
 */
export function invalidSlots(slots: DraftSlot[]): number[] {
  return slots.flatMap((s, i) => (slotPoints(s) === null ? [i] : []));
}

/**
 * Function: toSlotInputs
 *
 * Casillas en el formato que recibe el servidor. Exige que todas tengan puntos válidos (<invalidSlots> vacío).
 */
export function toSlotInputs(slots: DraftSlot[]): SlotInput[] {
  const pages = pagesOf(slots);
  return slots.map((s, i) => ({
    ...(s.questionId ? { questionId: s.questionId } : { randomCategoryId: s.randomCategoryId! }), points: slotPoints(s)!, page: pages[i]!,
  }));
}

/**
 * Function: firstOnFirstPage
 *
 * La primera casilla nunca abre página (tras quitar o mover).
 */
const firstOnFirstPage = (slots: DraftSlot[]) => slots.map((s, i) => (i === 0 && s.newPage ? { ...s, newPage: false } : s));

export function removeSlot(slots: DraftSlot[], key: string): DraftSlot[] {
  return firstOnFirstPage(slots.filter((s) => s.key !== key));
}

/**
 * Function: moveSlot
 *
 * Mueve una casilla; el salto de página va con ella y la primera nunca abre página.
 */
export function moveSlot(slots: DraftSlot[], from: number, to: number): DraftSlot[] {
  if (to < 0 || to >= slots.length || from === to) return slots;
  const next = [...slots];
  const [moved] = next.splice(from, 1);
  next.splice(to, 0, moved!);
  return firstOnFirstPage(next);
}
