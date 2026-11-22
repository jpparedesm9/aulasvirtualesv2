'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { isApiError } from '@/lib/api/problem';
import { bankApi, quizApi, resultsApi } from './api';
import type {
  AttemptDto, BankCategory, CopyInput, CopyResult, CopySource, CreateQuizInput, DeletedQuestion, ImportConfirmInput, ImportPreview, ImportResult, ManualGradeInput, OverrideInput,
  QuestionDto, QuestionFilter, QuestionInput, QuestionPage, QuestionStat, QuizDto, QuizMe, QuizOverride, QuizPatch, RegradeSummary, ResultFilter, ResultPage, SlotInput,
  StartedAttempt, StructureDto, ToGradeRow,
} from './types';

/**
 * File: quiz/hooks.ts
 *
 * TanStack Query hooks of the question bank, the quiz, the student's attempt and the staff's results, with their hierarchical cache keys
 * (`['quiz', courseId, …]`): invalidating a root refreshes everything that hangs from it.
 */

/**
 * Function: bankKey
 *
 * Root of a course's bank: invalidating it refreshes categories (their counts), lists and questions.
 */
export const bankKey = (courseId: string) => ['quiz', courseId, 'bank'] as const;
export const categoriesKey = (courseId: string) => [...bankKey(courseId), 'categories'] as const;
export const questionsKey = (courseId: string, { category, type, q }: QuestionFilter) =>
  [...bankKey(courseId), 'questions', category ?? 'ALL', type ?? 'ALL', q?.trim() ?? ''] as const;
export const questionKey = (courseId: string, id: string) => [...bankKey(courseId), 'question', id] as const;

export function useBankCategories(courseId: string | null) {
  return useQuery<BankCategory[]>({ queryKey: categoriesKey(courseId ?? ''), queryFn: () => bankApi.categories(courseId!), enabled: !!courseId });
}

/**
 * Function: useQuestions
 *
 * Active questions by name, 50 at a time (cursor). `courseId` null: no query (e.g. the source course has not been chosen yet).
 */
export function useQuestions(courseId: string | null, filter: QuestionFilter = {}) {
  return useInfiniteQuery<QuestionPage, Error, { pages: QuestionPage[]; pageParams: (string | null)[] }, ReturnType<typeof questionsKey>, string | null>({
    queryKey: questionsKey(courseId ?? '', filter),
    queryFn: ({ pageParam }) => bankApi.questions(courseId!, filter, pageParam),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
    enabled: !!courseId,
  });
}

export function useQuestion(courseId: string, id: string | null) {
  return useQuery<QuestionDto>({ queryKey: questionKey(courseId, id ?? ''), queryFn: () => bankApi.question(courseId, id!), enabled: !!id });
}

export interface SaveQuestionVars { id?: string; input: QuestionInput; /** When editing: leaves the original intact and creates another question. */ asNew?: boolean }

/**
 * Function: useSaveQuestion
 *
 * Create or edit a question. It invalidates the course's whole bank.
 */
export function useSaveQuestion(courseId: string) {
  const qc = useQueryClient();
  return useMutation<QuestionDto, Error, SaveQuestionVars>({
    mutationFn: ({ id, input, asNew }) => (id ? bankApi.updateQuestion(courseId, id, input, asNew) : bankApi.createQuestion(courseId, input)),
    onSuccess: () => qc.invalidateQueries({ queryKey: bankKey(courseId) }),
  });
}

/**
 * Function: useArchiveQuestion
 *
 * «Eliminar»: the server deletes it, or archives it if a quiz uses it (`archived`).
 */
export function useArchiveQuestion(courseId: string) {
  const qc = useQueryClient();
  return useMutation<DeletedQuestion, Error, string>({
    mutationFn: (id) => bankApi.deleteQuestion(courseId, id),
    onSuccess: () => qc.invalidateQueries({ queryKey: bankKey(courseId) }),
  });
}

/**
 * Function: useSaveCategory
 *
 * Create (`id` absent) or rename a category.
 */
export function useSaveCategory(courseId: string) {
  const qc = useQueryClient();
  return useMutation<BankCategory, Error, { id?: string; name: string }>({
    mutationFn: ({ id, name }) => (id ? bankApi.renameCategory(courseId, id, name) : bankApi.createCategory(courseId, name)),
    onSuccess: () => qc.invalidateQueries({ queryKey: categoriesKey(courseId) }),
  });
}

export function useDeleteCategory(courseId: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, string>({
    mutationFn: (id) => bankApi.deleteCategory(courseId, id),
    onSuccess: () => qc.invalidateQueries({ queryKey: bankKey(courseId) }),
  });
}

export function useImportPreview(courseId: string) {
  return useMutation<ImportPreview, Error, File>({ mutationFn: (file) => bankApi.importPreview(courseId, file) });
}

export function useImportConfirm(courseId: string) {
  const qc = useQueryClient();
  return useMutation<ImportResult, Error, ImportConfirmInput>({
    mutationFn: (input) => bankApi.importConfirm(courseId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: bankKey(courseId) }),
  });
}

export function useCopySources(courseId: string, enabled = true) {
  return useQuery<CopySource[]>({ queryKey: [...bankKey(courseId), 'copy-sources'] as const, queryFn: () => bankApi.copySources(courseId), enabled });
}

export function useCopyQuestions(courseId: string) {
  const qc = useQueryClient();
  return useMutation<CopyResult, Error, CopyInput>({
    mutationFn: (input) => bankApi.copy(courseId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: bankKey(courseId) }),
  });
}

// ---- the quiz

/**
 * Function: quizKey
 *
 * Everything of a quiz (configuration, structure, exceptions, student view): invalidating it refreshes it all.
 */
export const quizKey = (courseId: string, itemId: string) => ['quiz', courseId, 'quiz', itemId] as const;
export const structureKey = (courseId: string, itemId: string) => [...quizKey(courseId, itemId), 'structure'] as const;
export const overridesKey = (courseId: string, itemId: string) => [...quizKey(courseId, itemId), 'overrides'] as const;
export const quizMeKey = (courseId: string, itemId: string) => [...quizKey(courseId, itemId), 'me'] as const;

/**
 * Function: useQuiz
 *
 * The configuration (staff only).
 */
export function useQuiz(courseId: string, itemId: string, enabled = true) {
  return useQuery<QuizDto>({ queryKey: [...quizKey(courseId, itemId), 'config'] as const, queryFn: () => quizApi.get(courseId, itemId), enabled });
}

/**
 * Function: useCreateQuiz
 *
 * Creates the quiz: refreshes the course material (the new item).
 */
export function useCreateQuiz(courseId: string) {
  const qc = useQueryClient();
  return useMutation<QuizDto, Error, { sectionId: string; input: CreateQuizInput }>({
    mutationFn: ({ sectionId, input }) => quizApi.create(courseId, sectionId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['material', courseId] }),
  });
}

/**
 * Function: useSaveQuiz
 *
 * `PATCH` of the configuration; the title also changes the material.
 */
export function useSaveQuiz(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<QuizDto, Error, QuizPatch>({
    mutationFn: (patch) => quizApi.update(courseId, itemId, patch),
    onSuccess: () => Promise.all([qc.invalidateQueries({ queryKey: quizKey(courseId, itemId) }), qc.invalidateQueries({ queryKey: ['material', courseId] })]),
  });
}

export function useStructure(courseId: string, itemId: string) {
  return useQuery<StructureDto>({ queryKey: structureKey(courseId, itemId), queryFn: () => quizApi.structure(courseId, itemId) });
}

/**
 * Function: useSaveStructure
 *
 * Replaces the slots. A 409 `QUIZ_STRUCTURE_LOCKED` (the first attempt arrived) re-reads the quiz to show the lock.
 */
export function useSaveStructure(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<StructureDto, Error, SlotInput[]>({
    mutationFn: (slots) => quizApi.saveStructure(courseId, itemId, slots),
    onSuccess: (saved) => { qc.setQueryData(structureKey(courseId, itemId), saved); },
    onError: (e) => { if (isApiError(e) && e.code === 'QUIZ_STRUCTURE_LOCKED') void qc.invalidateQueries({ queryKey: quizKey(courseId, itemId) }); },
  });
}

export function useOverrides(courseId: string, itemId: string) {
  return useQuery<QuizOverride[]>({ queryKey: overridesKey(courseId, itemId), queryFn: () => quizApi.overrides(courseId, itemId) });
}

export function useSaveOverride(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<QuizOverride, Error, { userId: string; input: OverrideInput }>({
    mutationFn: ({ userId, input }) => quizApi.saveOverride(courseId, itemId, userId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: overridesKey(courseId, itemId) }),
  });
}

export function useDeleteOverride(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, string>({
    mutationFn: (userId) => quizApi.deleteOverride(courseId, itemId, userId),
    onSuccess: () => qc.invalidateQueries({ queryKey: overridesKey(courseId, itemId) }),
  });
}

/**
 * Function: useQuizMe
 *
 * The student's view. `enabled=false` for staff (the server answers 403).
 */
export function useQuizMe(courseId: string, itemId: string, enabled = true) {
  return useQuery<QuizMe>({ queryKey: quizMeKey(courseId, itemId), queryFn: () => quizApi.me(courseId, itemId), enabled });
}

/**
 * Function: useStartAttempt
 *
 * Start or resume. If the window or the attempts changed (409), the student's view is re-read.
 */
export function useStartAttempt(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<StartedAttempt, Error, string | undefined>({
    mutationFn: (password) => quizApi.start(courseId, itemId, password),
    onSuccess: () => qc.invalidateQueries({ queryKey: quizMeKey(courseId, itemId) }),
    onError: (e) => { if (isApiError(e) && (e.code === 'QUIZ_NOT_OPEN' || e.code === 'QUIZ_NO_ATTEMPTS_LEFT')) void qc.invalidateQueries({ queryKey: quizMeKey(courseId, itemId) }); },
  });
}

export function usePreviewAttempt(courseId: string, itemId: string) {
  return useMutation<StartedAttempt, Error, void>({ mutationFn: () => quizApi.preview(courseId, itemId) });
}

// ---- the attempt

export const attemptKey = (courseId: string, itemId: string, attemptId: string) => [...quizKey(courseId, itemId), 'attempt', attemptId] as const;

/**
 * Function: useAttempt
 *
 * The attempt. It is read again every time the screen mounts (`refetchOnMount: 'always'`): the timer takes `serverNow` on load and
 * the autosave follows the server's `seq`, so it never starts from an old copy (the screen waits for the new read). With the
 * screen open it does not re-read on its own (neither on returning to the tab nor to the network): it keeps its answers in memory; it is re-read on purpose when
 * the server says the attempt was closed.
 */
export function useAttempt(courseId: string, itemId: string, attemptId: string) {
  return useQuery<AttemptDto>({
    queryKey: attemptKey(courseId, itemId, attemptId),
    queryFn: () => quizApi.attempt(courseId, itemId, attemptId),
    staleTime: Infinity,
    refetchOnMount: 'always',
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  });
}

/**
 * Function: useSubmitAttempt
 *
 * Submits the attempt (idempotent). The caller puts the returned review into the query; the student's view in the classroom is re-read.
 */
export function useSubmitAttempt(courseId: string, itemId: string, attemptId: string) {
  const qc = useQueryClient();
  return useMutation<AttemptDto, Error, void>({
    mutationFn: () => quizApi.submit(courseId, itemId, attemptId),
    onSettled: () => qc.invalidateQueries({ queryKey: quizMeKey(courseId, itemId) }),
  });
}

// ---- staff results

/**
 * Function: resultsKey
 *
 * Everything of the results (attempts, statistics, to grade): invalidating it refreshes them.
 */
export const resultsKey = (courseId: string, itemId: string) => [...quizKey(courseId, itemId), 'results'] as const;
const resultAttemptsKey = (courseId: string, itemId: string) => [...resultsKey(courseId, itemId), 'attempts'] as const;
const statsKey = (courseId: string, itemId: string) => [...resultsKey(courseId, itemId), 'stats'] as const;
export const toGradeKey = (courseId: string, itemId: string, questionId: string | null) => [...resultsKey(courseId, itemId), 'to-grade', questionId ?? 'pending'] as const;

/**
 * Function: useResultAttempts
 *
 * The attempts table, 50 at a time by cursor; changing the filter starts over.
 */
export function useResultAttempts(courseId: string, itemId: string, filter: ResultFilter, enabled = true) {
  return useInfiniteQuery<ResultPage, Error, { pages: ResultPage[]; pageParams: (string | null)[] }, readonly unknown[], string | null>({
    queryKey: [...resultAttemptsKey(courseId, itemId), filter.group ?? 'ALL', filter.state ?? 'ALL'],
    queryFn: ({ pageParam }) => resultsApi.attempts(courseId, itemId, filter, pageParam),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
    enabled,
  });
}

/** An attempt as the staff sees it. */
export function useStaffAttempt(courseId: string, itemId: string, attemptId: string) {
  return useQuery<AttemptDto>({ queryKey: [...resultAttemptsKey(courseId, itemId), 'one', attemptId], queryFn: () => resultsApi.attempt(courseId, itemId, attemptId) });
}

export function useQuizStats(courseId: string, itemId: string, enabled = true) {
  return useQuery<QuestionStat[]>({ queryKey: statsKey(courseId, itemId), queryFn: () => resultsApi.stats(courseId, itemId), enabled });
}

/**
 * Function: useToGrade
 *
 * What has to be graded (`questionId` null: the pending essays; otherwise, the answers to that question). It is read on open and does not re-read on its own while grading: what is saved
 * is painted in place (`useGradeAnswer`) so the answer just graded does not disappear from under the focus.
 */
export function useToGrade(courseId: string, itemId: string, questionId: string | null) {
  return useQuery<ToGradeRow[]>({
    queryKey: toGradeKey(courseId, itemId, questionId), queryFn: () => resultsApi.toGrade(courseId, itemId, questionId),
    staleTime: Infinity, refetchOnMount: 'always', refetchOnWindowFocus: false,
  });
}

export interface GradeAnswerVars { attemptId: string; position: number; input: ManualGradeInput }

/**
 * Function: useGradeAnswer
 *
 * Grades an answer by hand: paints it graded in the open list and refreshes the attempts table and the statistics.
 */
export function useGradeAnswer(courseId: string, itemId: string, listQuestionId: string | null) {
  const qc = useQueryClient();
  return useMutation<AttemptDto, Error, GradeAnswerVars>({
    mutationFn: ({ attemptId, position, input }) => resultsApi.grade(courseId, itemId, attemptId, position, input),
    onSuccess: (_, { attemptId, position, input }) => {
      qc.setQueryData<ToGradeRow[]>(toGradeKey(courseId, itemId, listQuestionId), (rows) => rows?.map((r) => (r.attemptId === attemptId && r.position === position
        ? { ...r, points: input.points, comment: input.comment, manual: true } : r)));
      return Promise.all([
        qc.invalidateQueries({ queryKey: resultAttemptsKey(courseId, itemId) }),
        qc.invalidateQueries({ queryKey: statsKey(courseId, itemId) }),
      ]);
    },
  });
}

/**
 * Function: useRegradePreview
 *
 * The regrade preview (it writes nothing): it is requested again every time it is opened.
 */
export function useRegradePreview(courseId: string, itemId: string, questionId: string) {
  return useQuery<RegradeSummary>({
    queryKey: [...resultsKey(courseId, itemId), 'regrade', questionId], queryFn: () => resultsApi.regradePreview(courseId, itemId, questionId), gcTime: 0, staleTime: 0,
  });
}

/**
 * Function: useRegrade
 *
 * Regrades a question: refreshes the results (not the preview, which closes with the dialog).
 */
export function useRegrade(courseId: string, itemId: string) {
  const qc = useQueryClient();
  const root = resultsKey(courseId, itemId);
  return useMutation<RegradeSummary, Error, string>({
    mutationFn: (questionId) => resultsApi.regrade(courseId, itemId, questionId),
    onSuccess: () => qc.invalidateQueries({ queryKey: root, predicate: (q) => q.queryKey[root.length] !== 'regrade' }),
  });
}
