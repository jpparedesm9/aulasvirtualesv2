// Banco de preguntas de un curso (backend: `quiz/internal/web/BankController`, `ImportController`; spec frente E entrega 2 §10).

export type QuestionType = 'SINGLE_CHOICE' | 'MULTI_CHOICE' | 'TRUE_FALSE' | 'SHORT_ANSWER' | 'NUMERICAL' | 'MATCHING' | 'ORDERING' | 'ESSAY' | 'DESCRIPTION';
export const QUESTION_TYPES: readonly QuestionType[] = ['SINGLE_CHOICE', 'MULTI_CHOICE', 'TRUE_FALSE', 'SHORT_ANSWER', 'NUMERICAL', 'MATCHING', 'ORDERING', 'ESSAY', 'DESCRIPTION'];

export interface BankCategory { id: string; name: string; position: number; /** Preguntas activas (sin las archivadas). */ questionCount: number }

export type QuestionOrigin = 'MANUAL' | 'IMPORT' | 'COPY';
export interface QuestionSummary { id: string; categoryId: string; type: QuestionType; name: string; defaultPoints: number; version: number; origin: QuestionOrigin; updatedAt: string }
/** 50 por página, por nombre; `nextCursor` nulo al final. */
export interface QuestionPage { items: QuestionSummary[]; nextCursor: string | null }
export interface QuestionFilter { category?: string | null; type?: QuestionType | null; q?: string | null }

// ---- `data` de una pregunta (discriminador `type`, como `QuestionData` del backend). Los `id` son cortos y estables entre ediciones:
// la recalificación compara por `id`, así que una edición conserva los existentes y solo las filas nuevas reciben uno.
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
export type QuestionData = ChoiceData | TrueFalseData | ShortAnswerData | NumericalData | MatchingData | OrderingData | EssayData | DescriptionData;

export interface QuestionImage { assetId: string; /** URL firmada (10 min); nula si el archivo aún no está listo. */ url: string | null }
/** Un cuestionario con intentos que usa la pregunta: editarla cambia lo que esos intentos recalificarían. */
export interface QuizUse { itemId: string; title: string }

export interface QuestionDto {
  id: string; categoryId: string; type: QuestionType; name: string; textMd: string; images: QuestionImage[]; defaultPoints: number;
  generalFeedbackMd: string | null; data: QuestionData; version: number; origin: QuestionOrigin; archivedAt: string | null; createdAt: string; updatedAt: string;
  usedInQuizzesWithAttempts: QuizUse[];
}

/** Pregunta nueva o editada (se reemplaza entera). `categoryId` nulo: al crear, la categoría por omisión; al editar, la actual. */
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
