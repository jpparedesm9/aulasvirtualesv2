/**
 * File: quiz/types.ts
 *
 * Banco de preguntas y cuestionarios de un curso (backend: `quiz/internal/web/*Controller`; spec frente E entrega 2 §6, §10). Espejo de los
 * DTO del servidor.
 */
import type { ItemBlock, PublicationStatus } from '@/lib/api/types';

export type QuestionType = 'SINGLE_CHOICE' | 'MULTI_CHOICE' | 'TRUE_FALSE' | 'SHORT_ANSWER' | 'NUMERICAL' | 'MATCHING' | 'ORDERING' | 'ESSAY' | 'DESCRIPTION';
export const QUESTION_TYPES: readonly QuestionType[] = ['SINGLE_CHOICE', 'MULTI_CHOICE', 'TRUE_FALSE', 'SHORT_ANSWER', 'NUMERICAL', 'MATCHING', 'ORDERING', 'ESSAY', 'DESCRIPTION'];

export interface BankCategory { id: string; name: string; position: number; /** Preguntas activas (sin las archivadas). */ questionCount: number }

export type QuestionOrigin = 'MANUAL' | 'IMPORT' | 'COPY';
export interface QuestionSummary { id: string; categoryId: string; type: QuestionType; name: string; defaultPoints: number; version: number; origin: QuestionOrigin; updatedAt: string }
/** 50 por página, por nombre; `nextCursor` nulo al final. */
export interface QuestionPage { items: QuestionSummary[]; nextCursor: string | null }
export interface QuestionFilter { category?: string | null; type?: QuestionType | null; q?: string | null }

export interface ChoiceOption { id: string; text: string; /** −1 a 1, hasta 7 decimales (los «33,33333 %» de Moodle). */ fraction: number; feedbackMd: string | null }
export interface ChoiceData { type: 'choice'; options: ChoiceOption[]; shuffle: boolean }
export interface TrueFalseData { type: 'trueFalse'; correct: boolean; feedbackTrueMd: string | null; feedbackFalseMd: string | null }
export interface ShortAnswerItem { text: string; fraction: number; feedbackMd: string | null }
export interface ShortAnswerData { type: 'shortAnswer'; answers: ShortAnswerItem[]; caseSensitive: boolean; ignoreAccents: boolean }
export interface NumericalItem { value: number; tolerance: number | null; fraction: number; feedbackMd: string | null }
export interface NumericalData { type: 'numerical'; answers: NumericalItem[] }
export interface MatchingPair { id: string; prompt: string; answer: string }
export interface MatchingData { type: 'matching'; pairs: MatchingPair[]; distractors: string[] }
export interface OrderingItem { id: string; text: string }
/** Los elementos van en el orden correcto. */
export interface OrderingData { type: 'ordering'; items: OrderingItem[] }
export interface EssayData { type: 'essay'; minWords: number | null; maxWords: number | null; graderInfoMd: string | null }
export interface DescriptionData { type: 'description' }
/**
 * Type: QuestionData
 *
 * `data` de una pregunta (discriminador `type`, como `QuestionData` del backend): <ChoiceData>, <TrueFalseData>, <ShortAnswerData>,
 * <NumericalData>, <MatchingData>, <OrderingData>, <EssayData> o <DescriptionData>. Los `id` son cortos y estables entre ediciones: la
 * recalificación compara por `id`, así que una edición conserva los existentes y solo las filas nuevas reciben uno.
 */
export type QuestionData = ChoiceData | TrueFalseData | ShortAnswerData | NumericalData | MatchingData | OrderingData | EssayData | DescriptionData;

export interface QuestionImage { assetId: string; /** URL firmada (10 min); nula si el archivo aún no está listo. */ url: string | null }
/**
 * Interface: QuizUse
 *
 * Un cuestionario con intentos que usa la pregunta: editarla cambia lo que esos intentos recalificarían.
 */
export interface QuizUse { itemId: string; title: string }

/**
 * Interface: QuestionDto
 *
 * Pregunta del banco completa, con `usedInQuizzesWithAttempts` (los cuestionarios con intentos que la usan) y `archivedAt` si salió del banco.
 */
export interface QuestionDto {
  id: string; categoryId: string; type: QuestionType; name: string; textMd: string; images: QuestionImage[]; defaultPoints: number;
  generalFeedbackMd: string | null; data: QuestionData; version: number; origin: QuestionOrigin; archivedAt: string | null; createdAt: string; updatedAt: string;
  usedInQuizzesWithAttempts: QuizUse[];
}

/**
 * Interface: QuestionInput
 *
 * Pregunta nueva o editada (se reemplaza entera). `categoryId` nulo: al crear, la categoría por omisión; al editar, la actual.
 */
export interface QuestionInput {
  type: QuestionType; categoryId: string | null; name: string; textMd: string; images: string[]; defaultPoints: number | null; generalFeedbackMd: string | null; data: QuestionData;
}

/** `archived`: un cuestionario la usaba y se archivó en vez de borrarse. */
export interface DeletedQuestion { archived: boolean }

export interface QuestionImageUploadRequest { filename: string; contentType: string; sizeBytes: number }

// ---- copia desde otro curso
export interface CopySource { id: string; shortName: string; fullName: string }
export interface CopyInput { fromCourseId: string; questionIds: string[]; categoryIds: string[]; targetCategoryId: string | null }
export interface CopyResult { copied: number }

// ---- importación (Moodle XML o GIFT)
export interface ImportSkipped { index: number; name: string | null; /** `unsupportedType:<qtype>`, `invalid:<campo>` o `empty`. */ reason: string }
export interface ImportSimplified { index: number; name: string | null }
export interface ImportPreview {
  /** Confirma esta vista previa durante 15 minutos (solo quien la pidió). */
  token: string; format: 'XML' | 'GIFT'; total: number; byType: Partial<Record<QuestionType, number>>; categories: string[];
  skipped: ImportSkipped[]; simplified: ImportSimplified[];
}
export interface ImportConfirmInput { token: string; targetCategoryId: string | null }
export interface ImportResult { imported: number; categoriesCreated: number }

// ---- el cuestionario (backend: `QuizController`, `QuizStructureController`, `QuizOverrideController`, `AttemptController`)
export type QuizWindow = 'NOT_OPEN' | 'OPEN' | 'CLOSED';
export type GradeMethod = 'HIGHEST' | 'AVERAGE' | 'FIRST' | 'LAST';
export const GRADE_METHODS: readonly GradeMethod[] = ['HIGHEST', 'AVERAGE', 'FIRST', 'LAST'];
/**
 * Type: Paging
 *
 * `ALL` todas en una página; `EACH` una por página; `MANUAL` los saltos de la estructura.
 */
export type Paging = 'ALL' | 'EACH' | 'MANUAL';
export const PAGINGS: readonly Paging[] = ['ALL', 'EACH', 'MANUAL'];

/** Lo que ve el estudiante en un momento de la revisión. */
export interface ReviewMoment { marks: boolean; correctness: boolean; rightAnswer: boolean; feedback: boolean }
export interface ReviewOptions { afterAttempt: ReviewMoment; afterClose: ReviewMoment }

/**
 * Interface: QuizDto
 *
 * La configuración tal como la ve el personal (`GET /quizzes/{itemId}`, solo personal). `password` en claro: el docente la dicta.
 */
export interface QuizDto {
  itemId: string; sectionId: string; title: string; status: PublicationStatus; openAt: string | null; closeAt: string | null;
  timeLimitMinutes: number | null; /** Nulo = ilimitados. */ maxAttempts: number | null; gradeMethod: GradeMethod; maxPoints: number; password: string | null;
  shuffleQuestions: boolean; shuffleOptions: boolean; paging: Paging; review: ReviewOptions;
  /** Con algún intento real la estructura ya no se puede cambiar. */ structureLocked: boolean; attemptsCount: number;
  canEdit: boolean; canGrade: boolean; /** Periodo del curso cerrado. */ readOnly: boolean;
}

/**
 * Interface: QuizPatch
 *
 * `PATCH`: un campo ausente no cambia; `null` lo quita.
 */
export interface QuizPatch {
  title?: string; openAt?: string | null; closeAt?: string | null; timeLimitMinutes?: number | null; maxAttempts?: number | null; gradeMethod?: GradeMethod;
  maxPoints?: number; password?: string | null; shuffleQuestions?: boolean; shuffleOptions?: boolean; paging?: Paging; review?: ReviewOptions;
}

/** `block` ausente: «Evaluación». */
export interface CreateQuizInput { title: string; block?: ItemBlock }

/**
 * Interface: SlotView
 *
 * Una casilla de la estructura: fija (`questionId`) o al azar de una categoría (`randomCategoryId`).
 */
export interface SlotView {
  id: string; position: number; page: number; questionId: string | null; questionName: string | null; questionType: QuestionType | null;
  /** La pregunta fija dejó el banco (sigue en este cuestionario). */ archived: boolean; randomCategoryId: string | null; categoryName: string | null; points: number;
}
/**
 * Interface: ShortCategory
 *
 * Categoría con menos candidatas que casillas al azar: ningún intento podría empezar.
 */
export interface ShortCategory { categoryId: string; name: string; needed: number; available: number }
export interface StructureDto { slots: SlotView[]; totalPoints: number; shortCategories: ShortCategory[]; structureLocked: boolean }
/**
 * Interface: SlotInput
 *
 * El `PUT` reemplaza la lista entera; la posición es el orden.
 */
export interface SlotInput { questionId?: string; randomCategoryId?: string; points: number; page: number }

/**
 * Interface: QuizOverride
 *
 * Excepción de una persona; los campos nulos se heredan del cuestionario. `displayName` nulo si la cuenta ya no existe.
 */
export interface QuizOverride { userId: string; displayName: string | null; openAt: string | null; closeAt: string | null; timeLimitMinutes: number | null; maxAttempts: number | null }
export interface OverrideInput { openAt?: string; closeAt?: string; timeLimitMinutes?: number; maxAttempts?: number }

export type AttemptState = 'IN_PROGRESS' | 'SUBMITTED' | 'NEEDS_GRADING' | 'GRADED';
/**
 * Interface: MyAttempt
 *
 * Un intento en la vista del estudiante; `grade` solo si la revisión deja ver la nota y está calificado.
 */
export interface MyAttempt { id: string; number: number; state: AttemptState; startedAt: string; submittedAt?: string | null; grade?: number | null }
/**
 * Interface: QuizMe
 *
 * El cuestionario para el estudiante (`GET /me`), con su excepción aplicada. Los campos sin valor no vienen. `attemptsAllowed` ausente =
 * ilimitados; `attemptsUsed` cuenta también el que está en curso; `bestGrade`, según el método, solo si la revisión deja ver la nota.
 */
export interface QuizMe {
  window: QuizWindow; opensAt?: string | null; closesAt?: string | null; timeLimitMinutes?: number | null; attemptsAllowed?: number | null; attemptsUsed: number;
  gradeMethod: GradeMethod; maxPoints: number; passwordRequired: boolean; bestGrade?: number | null; inProgressAttemptId?: string | null; attempts: MyAttempt[];
}
export interface StartedAttempt { attemptId: string }

/**
 * Type: QuizResponse
 *
 * Respuesta a una pregunta del intento (backend: `AttemptViews`, `grading/Response`); el discriminador `type` elige la forma (como
 * `Response` del backend). Las claves de opciones, elementos, enunciados y respuestas son opacas y propias del intento (nunca los ids del
 * banco): lo que se manda usa esas mismas claves y el servidor las traduce.
 */
export type QuizResponse =
  | { type: 'chosen'; optionIds: string[] }
  | { type: 'bool'; value: boolean }
  /** Respuesta corta, numérica y ensayo. */
  | { type: 'text'; value: string }
  /** Clave del enunciado → clave de la respuesta elegida. */
  | { type: 'matched'; pairIdToAnswer: Record<string, string> }
  | { type: 'ordered'; itemIds: string[] };

/** Opción, elemento, enunciado o respuesta de emparejar, con su clave del intento. */
export interface AttemptOption { id: string; text: string }

/**
 * Type: AttemptOutcome
 *
 * «correct», «partial», «incorrect» o «needsGrading» (ensayo sin calificar).
 */
export type AttemptOutcome = 'correct' | 'partial' | 'incorrect' | 'needsGrading';

/**
 * Interface: AttemptQuestion
 *
 * Una pregunta del intento. `options`: opciones (opción múltiple), elementos (ordenar, barajados) o enunciados (emparejar); `answers`: las
 * respuestas sueltas de emparejar. Lo demás solo llega en la revisión y si la revisión lo deja ver; los campos ausentes no vienen.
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
 * El intento (`GET …/attempts/{id}` y la respuesta de `submit`). `serverNow`: la hora del servidor (el contador no se fía del reloj del
 * dispositivo). `review`: qué deja ver la revisión (ausente en curso); `grade` (sobre `maxPoints`), `rawPoints` y `rawMax`, solo si se ve
 * la nota y ya está calificado.
 */
export interface AttemptDto {
  id: string; number: number; state: AttemptState; preview?: boolean; startedAt: string; deadlineAt?: string | null; submittedAt?: string | null;
  serverNow: string; pages: number[][]; questions: AttemptQuestion[]; review?: ReviewMoment;
  grade?: number; rawPoints?: number; rawMax?: number; maxPoints?: number;
}

/**
 * Interface: AnswerInput
 *
 * Cuerpo de `PUT …/answers/{position}`: `response` nula borra la respuesta; `seq` mayor que el guardado o 409 `QUIZ_STALE_ANSWER`.
 */
export interface AnswerInput { response: QuizResponse | null; seq: number }

// ---- resultados del personal (backend: `QuizResultsController`; spec §8). Informe, calificar y CSV: `assignment:grade`, limitado a los
// paralelos de quien mira; recalificar: `course:update`. Los campos sin valor no vienen.

/** El filtro por estado de la tabla de intentos (`SUBMITTED` es efímero: nunca se filtra por él). */
export type ResultState = 'IN_PROGRESS' | 'NEEDS_GRADING' | 'GRADED';
/** `group`: un paralelo, `none` (sin paralelo) o nulo (todos). */
export interface ResultFilter { group: string | null; state: ResultState | null }
/** Una fila de la tabla. `durationSeconds`: solo enviado; `grade` (sobre `maxPoints`): solo calificado. */
export interface ResultRow { attemptId: string; userId: string; name: string; number: number; state: AttemptState; startedAt: string; durationSeconds?: number | null; grade?: number | null }
/** Por nombre, persona y número; `nextCursor` nulo al final. */
export interface ResultPage { items: ResultRow[]; nextCursor: string | null }

/** Una opción, un elemento de ordenar o un enunciado de emparejar de la foto del intento, con su id del banco. */
export interface OptionText { id: string; text: string }

/**
 * Interface: ToGradeRow
 *
 * Una respuesta para calificar a mano. `response`, en la forma del banco (no con las claves del intento), se lee con `options`: opción
 * múltiple, `optionIds` de `options`; ordenar, `itemIds` de `options` en el orden dado; emparejar, `pairIdToAnswer` va del id de un
 * enunciado de `options` al texto de la respuesta elegida. `points` y `comment`: lo ya calificado; `manual`: lo calificó una persona.
 */
export interface ToGradeRow {
  attemptId: string; userId: string; name: string; number: number; position: number; questionId: string; questionName: string; type: QuestionType;
  textMd: string; graderInfoMd?: string | null; options?: OptionText[] | null; pointsMax: number; response?: QuizResponse | null;
  points?: number | null; comment?: string | null; manual: boolean;
}
/** `points` de 0 al puntaje, hasta 2 decimales; `comment` hasta 10 000 caracteres (vacío lo quita). */
export interface ManualGradeInput { points: number; comment: string | null }

export interface OptionStat { optionId: string; text: string; chosen: number }
/**
 * Interface: QuestionStat
 *
 * El acierto de una pregunta del banco en los intentos enviados. `position`: la primera en la que salió; `answered`: respuestas no vacías;
 * `meanFraction` (0..1): ausente si ninguna tiene fracción (un ensayo sin calificar); `options`: en opción múltiple.
 */
export interface QuestionStat { position: number; questionId: string; name: string; type: QuestionType; answered: number; meanFraction?: number | null; options?: OptionStat[] | null }

/**
 * Type: RegradeIncompatibility
 *
 * Por qué no se puede recalificar: la pregunta cambió de tipo o de opciones (pares, elementos o respuestas de emparejar).
 */
export type RegradeIncompatibility = 'typeChanged' | 'optionsChanged';
/**
 * Interface: RegradeSummary
 *
 * Lo que cambia (o cambió) al recalificar, contado por intento: `unchangedManual`, las respuestas calificadas a mano, que no cambian.
 */
export interface RegradeSummary { changed: number; up: number; down: number; unchangedManual: number; incompatible?: { reason: RegradeIncompatibility } | null }
