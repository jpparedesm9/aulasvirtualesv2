'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { isApiError } from '@/lib/api/problem';
import { bankApi, quizApi } from './api';
import type {
  AttemptDto, BankCategory, CopyInput, CopyResult, CopySource, CreateQuizInput, DeletedQuestion, ImportConfirmInput, ImportPreview, ImportResult, OverrideInput, QuestionDto,
  QuestionFilter, QuestionInput, QuestionPage, QuizDto, QuizMe, QuizOverride, QuizPatch, SlotInput, StartedAttempt, StructureDto,
} from './types';

/** Raíz del banco de un curso: invalidarla refresca categorías (sus recuentos), listas y preguntas. */
export const bankKey = (courseId: string) => ['quiz', courseId, 'bank'] as const;
export const categoriesKey = (courseId: string) => [...bankKey(courseId), 'categories'] as const;
export const questionsKey = (courseId: string, { category, type, q }: QuestionFilter) =>
  [...bankKey(courseId), 'questions', category ?? 'ALL', type ?? 'ALL', q?.trim() ?? ''] as const;
export const questionKey = (courseId: string, id: string) => [...bankKey(courseId), 'question', id] as const;

export function useBankCategories(courseId: string | null) {
  return useQuery<BankCategory[]>({ queryKey: categoriesKey(courseId ?? ''), queryFn: () => bankApi.categories(courseId!), enabled: !!courseId });
}

/** Preguntas activas por nombre, de 50 en 50 (cursor). `courseId` nulo: sin consulta (p. ej. aún no se eligió el curso de origen). */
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

export interface SaveQuestionVars { id?: string; input: QuestionInput; /** Al editar: deja la original intacta y crea otra pregunta. */ asNew?: boolean }

/** Crear o editar una pregunta. */
export function useSaveQuestion(courseId: string) {
  const qc = useQueryClient();
  return useMutation<QuestionDto, Error, SaveQuestionVars>({
    mutationFn: ({ id, input, asNew }) => (id ? bankApi.updateQuestion(courseId, id, input, asNew) : bankApi.createQuestion(courseId, input)),
    onSuccess: () => qc.invalidateQueries({ queryKey: bankKey(courseId) }),
  });
}

/** «Eliminar»: el servidor la borra, o la archiva si un cuestionario la usa (`archived`). */
export function useArchiveQuestion(courseId: string) {
  const qc = useQueryClient();
  return useMutation<DeletedQuestion, Error, string>({
    mutationFn: (id) => bankApi.deleteQuestion(courseId, id),
    onSuccess: () => qc.invalidateQueries({ queryKey: bankKey(courseId) }),
  });
}

/** Crear (`id` ausente) o renombrar una categoría. */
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

// ---- el cuestionario

/** Todo lo de un cuestionario (configuración, estructura, excepciones, vista del estudiante): invalidarla lo refresca entero. */
export const quizKey = (courseId: string, itemId: string) => ['quiz', courseId, 'quiz', itemId] as const;
export const structureKey = (courseId: string, itemId: string) => [...quizKey(courseId, itemId), 'structure'] as const;
export const overridesKey = (courseId: string, itemId: string) => [...quizKey(courseId, itemId), 'overrides'] as const;
export const quizMeKey = (courseId: string, itemId: string) => [...quizKey(courseId, itemId), 'me'] as const;

/** La configuración (solo el personal). */
export function useQuiz(courseId: string, itemId: string, enabled = true) {
  return useQuery<QuizDto>({ queryKey: [...quizKey(courseId, itemId), 'config'] as const, queryFn: () => quizApi.get(courseId, itemId), enabled });
}

/** Crea el cuestionario: refresca el material del curso (el ítem nuevo). */
export function useCreateQuiz(courseId: string) {
  const qc = useQueryClient();
  return useMutation<QuizDto, Error, { sectionId: string; input: CreateQuizInput }>({
    mutationFn: ({ sectionId, input }) => quizApi.create(courseId, sectionId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['material', courseId] }),
  });
}

/** `PATCH` de la configuración; el título también cambia el material. */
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

/** Reemplaza las casillas. Un 409 `QUIZ_STRUCTURE_LOCKED` (llegó el primer intento) relee el cuestionario para mostrar el bloqueo. */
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

/** La vista del estudiante. `enabled=false` para el personal (el servidor responde 403). */
export function useQuizMe(courseId: string, itemId: string, enabled = true) {
  return useQuery<QuizMe>({ queryKey: quizMeKey(courseId, itemId), queryFn: () => quizApi.me(courseId, itemId), enabled });
}

/** Empezar o retomar. Si la ventana o los intentos cambiaron (409), se relee la vista del estudiante. */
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

// ---- el intento

export const attemptKey = (courseId: string, itemId: string, attemptId: string) => [...quizKey(courseId, itemId), 'attempt', attemptId] as const;

/**
 * El intento. Se lee de nuevo cada vez que se monta la pantalla (`refetchOnMount: 'always'`): el contador toma `serverNow` al cargar y
 * el autoguardado sigue los `seq` del servidor, así que nunca se arranca de una copia vieja (la pantalla espera a la lectura nueva). Con la
 * pantalla abierta no se relee solo (ni al volver a la pestaña ni a la red): lleva sus respuestas en memoria; se relee a propósito cuando
 * el servidor dice que el intento se cerró.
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

/** Envía el intento (idempotente). Quien llama pone la revisión devuelta en la consulta; la vista del estudiante en el aula se relee. */
export function useSubmitAttempt(courseId: string, itemId: string, attemptId: string) {
  const qc = useQueryClient();
  return useMutation<AttemptDto, Error, void>({
    mutationFn: () => quizApi.submit(courseId, itemId, attemptId),
    onSettled: () => qc.invalidateQueries({ queryKey: quizMeKey(courseId, itemId) }),
  });
}
