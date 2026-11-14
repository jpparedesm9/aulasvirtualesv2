import type { MaterialItemDto } from '@/lib/api/types';
import type { QuizDto, QuizMe, SlotView, StructureDto } from '@/lib/quiz/types';

/** Datos de las pruebas del cuestionario (solo pruebas). El `fetch` simulado es el del banco: `../questions/fixtures`. */

export const quizItem: MaterialItemDto = {
  id: 'z1', sectionId: 's1', kind: 'QUIZ', block: 'ASSESSMENT', title: 'Prueba 1', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true,
  file: null, link: null, video: null,
};

export const quiz = (over: Partial<QuizDto> = {}): QuizDto => ({
  itemId: 'z1', sectionId: 's1', title: 'Prueba 1', status: 'DRAFT', openAt: null, closeAt: null, timeLimitMinutes: null, maxAttempts: 1, gradeMethod: 'HIGHEST',
  maxPoints: 10, password: null, shuffleQuestions: false, shuffleOptions: false, paging: 'ALL',
  review: { afterAttempt: { marks: true, correctness: false, rightAnswer: false, feedback: false }, afterClose: { marks: true, correctness: true, rightAnswer: true, feedback: true } },
  structureLocked: false, attemptsCount: 0, canEdit: true, canGrade: true, readOnly: false, ...over,
});

export const slot = (over: Partial<SlotView> = {}): SlotView => ({
  id: 'sl1', position: 0, page: 1, questionId: 'q1', questionName: 'Capital de Ecuador', questionType: 'SINGLE_CHOICE', archived: false,
  randomCategoryId: null, categoryName: null, points: 1, ...over,
});

export const structure = (over: Partial<StructureDto> = {}): StructureDto => ({ slots: [], totalPoints: 0, shortCategories: [], structureLocked: false, ...over });

export const me = (over: Partial<QuizMe> = {}): QuizMe => ({
  window: 'OPEN', attemptsUsed: 0, attemptsAllowed: 1, gradeMethod: 'HIGHEST', maxPoints: 10, passwordRequired: false, attempts: [], ...over,
});
