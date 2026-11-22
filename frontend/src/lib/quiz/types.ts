/**
 * File: quiz/types.ts
 *
 * Question bank and quizzes of a course (backend: `quiz/internal/web/*Controller`; spec frente E delivery 2 §6, §10). Mirror of the
 * server DTOs.
 */
import type { ItemBlock, PublicationStatus } from '@/lib/api/types';

export type QuestionType = 'SINGLE_CHOICE' | 'MULTI_CHOICE' | 'TRUE_FALSE' | 'SHORT_ANSWER' | 'NUMERICAL' | 'MATCHING' | 'ORDERING' | 'ESSAY' | 'DESCRIPTION';
export const QUESTION_TYPES: readonly QuestionType[] = ['SINGLE_CHOICE', 'MULTI_CHOICE', 'TRUE_FALSE', 'SHORT_ANSWER', 'NUMERICAL', 'MATCHING', 'ORDERING', 'ESSAY', 'DESCRIPTION'];

export interface BankCategory { id: string; name: string; position: number; /** Active questions (without the archived ones). */ questionCount: number }

export type QuestionOrigin = 'MANUAL' | 'IMPORT' | 'COPY';
export interface QuestionSummary { id: string; categoryId: string; type: QuestionType; name: string; defaultPoints: number; version: number; origin: QuestionOrigin; updatedAt: string }
/** 50 per page, by name; `nextCursor` null at the end. */
export interface QuestionPage { items: QuestionSummary[]; nextCursor: string | null }
export interface QuestionFilter { category?: string | null; type?: QuestionType | null; q?: string | null }

export interface ChoiceOption { id: string; text: string; /** −1 to 1, up to 7 decimals (Moodle's «33,33333 %»). */ fraction: number; feedbackMd: string | null }
export interface ChoiceData { type: 'choice'; options: ChoiceOption[]; shuffle: boolean }
export interface TrueFalseData { type: 'trueFalse'; correct: boolean; feedbackTrueMd: string | null; feedbackFalseMd: string | null }
export interface ShortAnswerItem { text: string; fraction: number; feedbackMd: string | null }
export interface ShortAnswerData { type: 'shortAnswer'; answers: ShortAnswerItem[]; caseSensitive: boolean; ignoreAccents: boolean }
export interface NumericalItem { value: number; tolerance: number | null; fraction: number; feedbackMd: string | null }
export interface NumericalData { type: 'numerical'; answers: NumericalItem[] }
export interface MatchingPair { id: string; prompt: string; answer: string }
export interface MatchingData { type: 'matching'; pairs: MatchingPair[]; distractors: string[] }
export interface OrderingItem { id: string; text: string }
/** The elements are in the correct order. */
export interface OrderingData { type: 'ordering'; items: OrderingItem[] }
export interface EssayData { type: 'essay'; minWords: number | null; maxWords: number | null; graderInfoMd: string | null }
export interface DescriptionData { type: 'description' }
/**
 * Type: QuestionData
 *
 * `data` of a question (`type` discriminator, like the backend's `QuestionData`): <ChoiceData>, <TrueFalseData>, <ShortAnswerData>,
 * <NumericalData>, <MatchingData>, <OrderingData>, <EssayData> or <DescriptionData>. The `id` values are short and stable across edits: the
 * regrade compares by `id`, so an edit keeps the existing ones and only the new rows receive one.
 */
export type QuestionData = ChoiceData | TrueFalseData | ShortAnswerData | NumericalData | MatchingData | OrderingData | EssayData | DescriptionData;

export interface QuestionImage { assetId: string; /** Signed URL (10 min); null if the file is not ready yet. */ url: string | null }
/**
 * Interface: QuizUse
 *
 * A quiz with attempts that uses the question: editing it changes what those attempts would regrade.
 */
export interface QuizUse { itemId: string; title: string }

/**
 * Interface: QuestionDto
 *
 * Complete bank question, with `usedInQuizzesWithAttempts` (the quizzes with attempts that use it) and `archivedAt` if it left the bank.
 */
export interface QuestionDto {
  id: string; categoryId: string; type: QuestionType; name: string; textMd: string; images: QuestionImage[]; defaultPoints: number;
  generalFeedbackMd: string | null; data: QuestionData; version: number; origin: QuestionOrigin; archivedAt: string | null; createdAt: string; updatedAt: string;
  usedInQuizzesWithAttempts: QuizUse[];
}

/**
 * Interface: QuestionInput
 *
 * New or edited question (replaced whole). `categoryId` null: when creating, the default category; when editing, the current one.
 */
export interface QuestionInput {
  type: QuestionType; categoryId: string | null; name: string; textMd: string; images: string[]; defaultPoints: number | null; generalFeedbackMd: string | null; data: QuestionData;
}

/** `archived`: a quiz was using it and it was archived instead of deleted. */
export interface DeletedQuestion { archived: boolean }

export interface QuestionImageUploadRequest { filename: string; contentType: string; sizeBytes: number }

// ---- copy from another course
export interface CopySource { id: string; shortName: string; fullName: string }
export interface CopyInput { fromCourseId: string; questionIds: string[]; categoryIds: string[]; targetCategoryId: string | null }
export interface CopyResult { copied: number }

// ---- import (Moodle XML or GIFT)
export interface ImportSkipped { index: number; name: string | null; /** `unsupportedType:<qtype>`, `invalid:<field>` or `empty`. */ reason: string }
export interface ImportSimplified { index: number; name: string | null }
export interface ImportPreview {
  /** Confirms this preview for 15 minutes (only whoever requested it). */
  token: string; format: 'XML' | 'GIFT'; total: number; byType: Partial<Record<QuestionType, number>>; categories: string[];
  skipped: ImportSkipped[]; simplified: ImportSimplified[];
}
export interface ImportConfirmInput { token: string; targetCategoryId: string | null }
export interface ImportResult { imported: number; categoriesCreated: number }

// ---- the quiz (backend: `QuizController`, `QuizStructureController`, `QuizOverrideController`, `AttemptController`)
export type QuizWindow = 'NOT_OPEN' | 'OPEN' | 'CLOSED';
export type GradeMethod = 'HIGHEST' | 'AVERAGE' | 'FIRST' | 'LAST';
export const GRADE_METHODS: readonly GradeMethod[] = ['HIGHEST', 'AVERAGE', 'FIRST', 'LAST'];
/**
 * Type: Paging
 *
 * `ALL` all on one page; `EACH` one per page; `MANUAL` the structure's breaks.
 */
export type Paging = 'ALL' | 'EACH' | 'MANUAL';
export const PAGINGS: readonly Paging[] = ['ALL', 'EACH', 'MANUAL'];

/** What the student sees at a moment of the review. */
export interface ReviewMoment { marks: boolean; correctness: boolean; rightAnswer: boolean; feedback: boolean }
export interface ReviewOptions { afterAttempt: ReviewMoment; afterClose: ReviewMoment }

/**
 * Interface: QuizDto
 *
 * The configuration as the staff sees it (`GET /quizzes/{itemId}`, staff only). `password` in plain text: the teacher dictates it.
 */
export interface QuizDto {
  itemId: string; sectionId: string; title: string; status: PublicationStatus; openAt: string | null; closeAt: string | null;
  timeLimitMinutes: number | null; /** Null = unlimited. */ maxAttempts: number | null; gradeMethod: GradeMethod; maxPoints: number; password: string | null;
  shuffleQuestions: boolean; shuffleOptions: boolean; paging: Paging; review: ReviewOptions;
  /** With any real attempt the structure can no longer be changed. */ structureLocked: boolean; attemptsCount: number;
  canEdit: boolean; canGrade: boolean; /** Course period closed. */ readOnly: boolean;
}

/**
 * Interface: QuizPatch
 *
 * `PATCH`: an absent field does not change; `null` removes it.
 */
export interface QuizPatch {
  title?: string; openAt?: string | null; closeAt?: string | null; timeLimitMinutes?: number | null; maxAttempts?: number | null; gradeMethod?: GradeMethod;
  maxPoints?: number; password?: string | null; shuffleQuestions?: boolean; shuffleOptions?: boolean; paging?: Paging; review?: ReviewOptions;
}

/** `block` absent: «Evaluación». */
export interface CreateQuizInput { title: string; block?: ItemBlock }

/**
 * Interface: SlotView
 *
 * A slot of the structure: fixed (`questionId`) or random from a category (`randomCategoryId`).
 */
export interface SlotView {
  id: string; position: number; page: number; questionId: string | null; questionName: string | null; questionType: QuestionType | null;
  /** The fixed question left the bank (it remains in this quiz). */ archived: boolean; randomCategoryId: string | null; categoryName: string | null; points: number;
}
/**
 * Interface: ShortCategory
 *
 * Category with fewer candidates than random slots: no attempt could start.
 */
export interface ShortCategory { categoryId: string; name: string; needed: number; available: number }
export interface StructureDto { slots: SlotView[]; totalPoints: number; shortCategories: ShortCategory[]; structureLocked: boolean }
/**
 * Interface: SlotInput
 *
 * The `PUT` replaces the whole list; the position is the order.
 */
export interface SlotInput { questionId?: string; randomCategoryId?: string; points: number; page: number }

/**
 * Interface: QuizOverride
 *
 * A person's exception; null fields are inherited from the quiz. `displayName` null if the account no longer exists.
 */
export interface QuizOverride { userId: string; displayName: string | null; openAt: string | null; closeAt: string | null; timeLimitMinutes: number | null; maxAttempts: number | null }
export interface OverrideInput { openAt?: string; closeAt?: string; timeLimitMinutes?: number; maxAttempts?: number }

export type AttemptState = 'IN_PROGRESS' | 'SUBMITTED' | 'NEEDS_GRADING' | 'GRADED';
/**
 * Interface: MyAttempt
 *
 * An attempt in the student's view; `grade` only if the review shows the grade and it is graded.
 */
export interface MyAttempt { id: string; number: number; state: AttemptState; startedAt: string; submittedAt?: string | null; grade?: number | null }
/**
 * Interface: QuizMe
 *
 * The quiz for the student (`GET /me`), with their exception applied. Fields without a value do not come. `attemptsAllowed` absent =
 * unlimited; `attemptsUsed` also counts the one in progress; `bestGrade`, according to the method, only if the review shows the grade.
 */
export interface QuizMe {
  window: QuizWindow; opensAt?: string | null; closesAt?: string | null; timeLimitMinutes?: number | null; attemptsAllowed?: number | null; attemptsUsed: number;
  gradeMethod: GradeMethod; maxPoints: number; passwordRequired: boolean; bestGrade?: number | null; inProgressAttemptId?: string | null; attempts: MyAttempt[];
}
export interface StartedAttempt { attemptId: string }

/**
 * Type: QuizResponse
 *
 * Response to an attempt question (backend: `AttemptViews`, `grading/Response`); the `type` discriminator picks the shape (like the backend's
 * `Response`). The keys of options, items, statements and answers are opaque and belong to the attempt (never the bank's ids):
 * what is sent uses those same keys and the server translates them.
 */
export type QuizResponse =
  | { type: 'chosen'; optionIds: string[] }
  | { type: 'bool'; value: boolean }
  /** Short answer, numerical and essay. */
  | { type: 'text'; value: string }
  /** Statement key → key of the chosen answer. */
  | { type: 'matched'; pairIdToAnswer: Record<string, string> }
  | { type: 'ordered'; itemIds: string[] };

/** Option, item, statement or answer of a matching question, with its attempt key. */
export interface AttemptOption { id: string; text: string }

/**
 * Type: AttemptOutcome
 *
 * «correct», «partial», «incorrect» or «needsGrading» (ungraded essay).
 */
export type AttemptOutcome = 'correct' | 'partial' | 'incorrect' | 'needsGrading';

/**
 * Interface: AttemptQuestion
 *
 * A question of the attempt. `options`: options (multiple choice), items (ordering, shuffled) or statements (matching); `answers`: the
 * loose answers of matching. The rest only arrives in the review and if the review lets it be seen; absent fields do not come.
 */
export interface AttemptQuestion {
  position: number; page: number; type: QuestionType; textMd: string; images: QuestionImage[]; pointsMax: number;
  options?: AttemptOption[]; answers?: AttemptOption[]; minWords?: number; maxWords?: number;
  response?: QuizResponse | null; seq: number; flagged: boolean;
  points?: number; outcome?: AttemptOutcome; rightAnswer?: QuizResponse; feedbackMd?: string; generalFeedbackMd?: string; comment?: string;
}

/**
 * Interface: AttemptDto
 *
 * The attempt (`GET …/attempts/{id}` and the `submit` response). `serverNow`: the server's time (the timer does not trust the
 * device's clock). `review`: what the review shows (absent in progress); `grade` (out of `maxPoints`), `rawPoints` and `rawMax`, only if the
 * grade is shown and it is already graded.
 */
export interface AttemptDto {
  id: string; number: number; state: AttemptState; preview?: boolean; startedAt: string; deadlineAt?: string | null; submittedAt?: string | null;
  serverNow: string; pages: number[][]; questions: AttemptQuestion[]; review?: ReviewMoment;
  grade?: number; rawPoints?: number; rawMax?: number; maxPoints?: number;
}

/**
 * Interface: AnswerInput
 *
 * Body of `PUT …/answers/{position}`: `response` null deletes the answer; `seq` greater than the saved one or 409 `QUIZ_STALE_ANSWER`.
 */
export interface AnswerInput { response: QuizResponse | null; seq: number }

// ---- staff results (backend: `QuizResultsController`; spec §8). Report, grading and CSV: `assignment:grade`, limited to the
// groups (paralelos) of the viewer; regrade: `course:update`. Fields without a value do not come.

/** The status filter of the attempts table (`SUBMITTED` is ephemeral: it is never filtered by). */
export type ResultState = 'IN_PROGRESS' | 'NEEDS_GRADING' | 'GRADED';
/** `group`: a group (paralelo), `none` (no group) or null (all). */
export interface ResultFilter { group: string | null; state: ResultState | null }
/** A row of the table. `durationSeconds`: submitted only; `grade` (out of `maxPoints`): graded only. */
export interface ResultRow { attemptId: string; userId: string; name: string; number: number; state: AttemptState; startedAt: string; durationSeconds?: number | null; grade?: number | null }
/** By name, person and number; `nextCursor` null at the end. */
export interface ResultPage { items: ResultRow[]; nextCursor: string | null }

/** An option, an ordering item or a matching statement from the attempt's snapshot, with its bank id. */
export interface OptionText { id: string; text: string }

/**
 * Interface: ToGradeRow
 *
 * An answer to grade by hand. `response`, in the bank's shape (not with the attempt's keys), is read with `options`: multiple
 * choice, `optionIds` of `options`; ordering, `itemIds` of `options` in the given order; matching, `pairIdToAnswer` goes from the id of a
 * statement in `options` to the text of the chosen answer. `points` and `comment`: what is already graded; `manual`: a person graded it.
 */
export interface ToGradeRow {
  attemptId: string; userId: string; name: string; number: number; position: number; questionId: string; questionName: string; type: QuestionType;
  textMd: string; graderInfoMd?: string | null; options?: OptionText[] | null; pointsMax: number; response?: QuizResponse | null;
  points?: number | null; comment?: string | null; manual: boolean;
}
/** `points` from 0 to the score, up to 2 decimals; `comment` up to 10 000 characters (empty removes it). */
export interface ManualGradeInput { points: number; comment: string | null }

export interface OptionStat { optionId: string; text: string; chosen: number }
/**
 * Interface: QuestionStat
 *
 * The success rate of a bank question across the submitted attempts. `position`: the first one in which it appeared; `answered`: non-empty answers;
 * `meanFraction` (0..1): absent if none has a fraction (an ungraded essay); `options`: in multiple choice.
 */
export interface QuestionStat { position: number; questionId: string; name: string; type: QuestionType; answered: number; meanFraction?: number | null; options?: OptionStat[] | null }

/**
 * Type: RegradeIncompatibility
 *
 * Why it cannot be regraded: the question changed type or options (pairs, items or matching answers).
 */
export type RegradeIncompatibility = 'typeChanged' | 'optionsChanged';
/**
 * Interface: RegradeSummary
 *
 * What changes (or changed) on regrading, counted per attempt: `unchangedManual`, the answers graded by hand, which do not change.
 */
export interface RegradeSummary { changed: number; up: number; down: number; unchangedManual: number; incompatible?: { reason: RegradeIncompatibility } | null }
