import { normalizePoints } from '@/lib/assignment/rules';
import type { QuestionType, SlotInput, SlotView } from './types';

/**
 * File: quiz/structure.ts
 *
 * Editing of a quiz's structure (slots, points and pages) in the browser, with pure functions over <DraftSlot>.
 */

/**
 * Constants: MAX_SLOTS, MAX_SLOT_POINTS
 *
 * Same caps as the server (`StructureService`): up to 200 slots; each scores (0, 100] with 2 decimals (a fixed description, 0).
 */
export const MAX_SLOTS = 200;
export const MAX_SLOT_POINTS = 100;

/**
 * Interface: DraftSlot
 *
 * A slot while being edited: the points as typed and whether it starts a new page (the first never does).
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
 * Editable draft from the saved slots; a slot opens a page if its page differs from the previous one's.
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
 * Fixed slot with a bank question; a description does not score.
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
 * `count` random slots from a category, with `points` each.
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
 * The points of a slot (0 if it is a description), or `null` if invalid: they must be greater than 0 and not exceed <MAX_SLOT_POINTS>.
 */
export function slotPoints(s: DraftSlot): number | null {
  if (isDescription(s)) return 0;
  const p = normalizePoints(s.points);
  return p !== null && p > 0 && p <= MAX_SLOT_POINTS ? p : null;
}

/**
 * Function: totalPoints
 *
 * Sum of the valid points, without floating-point errors (in hundredths).
 */
export function totalPoints(slots: DraftSlot[]): number {
  return slots.reduce((sum, s) => sum + Math.round((slotPoints(s) ?? 0) * 100), 0) / 100;
}

/**
 * Function: pagesOf
 *
 * The page of each slot (from 1).
 */
export function pagesOf(slots: DraftSlot[]): number[] {
  let page = 1;
  return slots.map((s, i) => (i > 0 && s.newPage ? ++page : page));
}

/**
 * Function: invalidSlots
 *
 * Indexes of the slots with out-of-range points.
 */
export function invalidSlots(slots: DraftSlot[]): number[] {
  return slots.flatMap((s, i) => (slotPoints(s) === null ? [i] : []));
}

/**
 * Function: toSlotInputs
 *
 * Slots in the format the server receives. It requires all of them to have valid points (<invalidSlots> empty).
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
 * The first slot never opens a page (after removing or moving).
 */
const firstOnFirstPage = (slots: DraftSlot[]) => slots.map((s, i) => (i === 0 && s.newPage ? { ...s, newPage: false } : s));

export function removeSlot(slots: DraftSlot[], key: string): DraftSlot[] {
  return firstOnFirstPage(slots.filter((s) => s.key !== key));
}

/**
 * Function: moveSlot
 *
 * Moves a slot; the page break goes with it and the first one never opens a page.
 */
export function moveSlot(slots: DraftSlot[], from: number, to: number): DraftSlot[] {
  if (to < 0 || to >= slots.length || from === to) return slots;
  const next = [...slots];
  const [moved] = next.splice(from, 1);
  next.splice(to, 0, moved!);
  return firstOnFirstPage(next);
}
