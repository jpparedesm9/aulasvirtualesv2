import { OBJECTIVE_MIN_FOR_PLAN, type DesignBrief } from './types';

/**
 * File: designer/brief-form.ts
 *
 * Pure rules of the "Describe" form: word counting, pending-changes detection and the validation required to propose a plan.
 */

/**
 * Function: countWords
 *
 * Counts the words of a text, splitting on runs of whitespace.
 *
 * Parameters:
 *
 *    text - Any text.
 *
 * Returns:
 *
 *    The number of words; 0 for an empty or whitespace-only text.
 */
export function countWords(text: string): number {
  const trimmed = text.trim();
  return trimmed === '' ? 0 : trimmed.split(/\s+/).length;
}

/**
 * Function: isBriefDirty
 *
 * Whether two briefs differ, field by field. The blocks are compared as a set: their order does not matter.
 */
export function isBriefDirty(a: DesignBrief, b: DesignBrief): boolean {
  if (a.objective !== b.objective || a.durationWeeks !== b.durationWeeks || a.level !== b.level || a.language !== b.language || a.tone !== b.tone) return true;
  const inB = new Set(b.blocks);
  const inA = new Set(a.blocks);
  return inA.size !== inB.size || [...inA].some((block) => !inB.has(block));
}

/**
 * Function: validateForPlan
 *
 * Full validation required to propose a plan (saving a draft only needs the soft limits). An objective over its maximum is not
 * validated here: the field limits it with `maxLength`.
 *
 * Returns:
 *
 *    The failing fields: `objective` is `required` when blank and `tooShort` under the minimum for a plan; `blocks` is
 *    `required` when none is selected. An empty object means the brief is valid.
 */
export function validateForPlan(brief: DesignBrief): { objective?: 'required' | 'tooShort'; blocks?: 'required' } {
  const errors: { objective?: 'required' | 'tooShort'; blocks?: 'required' } = {};
  const objective = brief.objective.trim();
  if (objective === '') errors.objective = 'required';
  else if (objective.length < OBJECTIVE_MIN_FOR_PLAN) errors.objective = 'tooShort';
  if (brief.blocks.length === 0) errors.blocks = 'required';
  return errors;
}
