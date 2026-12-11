import type { ItemBlock } from '@/lib/api/types';

/**
 * File: designer/types.ts
 *
 * Types and limits of the unit design draft (class designer, "Describe" step). They mirror the JSON of
 * `/api/tenant/sections/{sectionId}/design`.
 */

/**
 * Type: DesignerAi
 *
 * Whether the AI can be used by this institution right now; it does not block anything in the "Describe" step.
 */
export type DesignerAi = 'READY' | 'NOT_IN_PLAN' | 'QUOTA_EXHAUSTED' | 'NOT_CONFIGURED';

/** Type: DesignTone - Voice of the generated unit. */
export type DesignTone = 'WARM' | 'FORMAL' | 'MOTIVATING';

/** Type: DesignLanguage - Language of the generated unit. */
export type DesignLanguage = 'es' | 'en';

/**
 * Interface: DesignBrief
 *
 * The six fields the teacher describes. `level` is free text (empty when not set); `blocks` is a non-empty subset of the
 * five material blocks when proposing a plan.
 */
export interface DesignBrief {
  objective: string;
  durationWeeks: number;
  level: string;
  language: DesignLanguage;
  tone: DesignTone;
  blocks: ItemBlock[];
}

/** Interface: DesignSource - A pasted-text source; the full text never travels back, only its title and word count. */
export interface DesignSource {
  id: string;
  kind: 'TEXT';
  title: string;
  words: number;
}

/**
 * Interface: DesignDraft
 *
 * Full response of every design endpoint. `saved` is false until the teacher saves the brief at least once (a draft created
 * only by adding a source is not saved). `levelSuggestions` are the levels already used in saved drafts of the same course.
 */
export interface DesignDraft {
  sectionId: string;
  courseId: string;
  saved: boolean;
  brief: DesignBrief;
  sources: DesignSource[];
  levelSuggestions: string[];
  ai: DesignerAi;
  updatedAt: string | null;
}

/** Constant: DURATION_WEEKS - Allowed unit durations, in weeks. */
export const DURATION_WEEKS = [1, 2, 3, 4, 6, 8] as const;
/** Constant: TONES - Allowed tones. */
export const TONES: readonly DesignTone[] = ['WARM', 'FORMAL', 'MOTIVATING'];
/** Constant: LANGUAGES - Allowed languages. */
export const LANGUAGES: readonly DesignLanguage[] = ['es', 'en'];

/** Constant: MAX_SOURCES - Sources allowed per unit. */
export const MAX_SOURCES = 5;
/** Constant: OBJECTIVE_MAX - Maximum length of the objective. */
export const OBJECTIVE_MAX = 2000;
/** Constant: OBJECTIVE_MIN_FOR_PLAN - Minimum trimmed length of the objective to propose a plan. */
export const OBJECTIVE_MIN_FOR_PLAN = 20;
/** Constant: LEVEL_MAX - Maximum length of the level. */
export const LEVEL_MAX = 60;
/** Constant: SOURCE_TITLE_MAX - Maximum length of a source title. */
export const SOURCE_TITLE_MAX = 120;
/** Constant: SOURCE_BODY_MAX - Maximum length of a pasted source text. */
export const SOURCE_BODY_MAX = 20000;
