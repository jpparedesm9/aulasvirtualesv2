'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { bankApi } from './api';
import type {
  BankCategory, CopyInput, CopyResult, CopySource, DeletedQuestion, ImportConfirmInput, ImportPreview, ImportResult, QuestionDto, QuestionFilter, QuestionInput, QuestionPage,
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
