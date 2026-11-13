'use client';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { gradebookApi } from './api';
import type { CellValue, ClosePreview, CloseResult, ExemptInput, GradeInput, GridFilter, GridView, HistoryEntry, ImportResult, StructureView } from './types';

/** De aquí cuelga todo lo del libro de un curso (invalidarla vuelve a leer la cuadrícula, la estructura y las vistas previas). */
export const gradebookKey = (courseId: string) => ['gradebook', courseId] as const;
export const gradebookGridKey = (courseId: string, f: GridFilter) => [...gradebookKey(courseId), 'grid', f.group, f.q.trim(), f.page] as const;

/** Al cambiar de página o de filtro se sigue viendo la anterior hasta que llega la nueva (sin parpadeo de la cuadrícula). */
export function useGradebookGrid(courseId: string, filter: GridFilter) {
  return useQuery<GridView>({ queryKey: gradebookGridKey(courseId, filter), queryFn: () => gradebookApi.grid(courseId, filter), placeholderData: keepPreviousData });
}

/** Tras escribir una celda se vuelve a leer: cambian los totales y la versión. */
export function useInvalidateGradebook(courseId: string) {
  const qc = useQueryClient();
  return () => qc.invalidateQueries({ queryKey: gradebookKey(courseId) });
}

export function useGradeCell(courseId: string) {
  return useMutation<CellValue, Error, GradeInput>({ mutationFn: (input) => gradebookApi.grade(courseId, input) });
}

export function useExemptCell(courseId: string) {
  return useMutation<CellValue, Error, ExemptInput>({ mutationFn: (input) => gradebookApi.exempt(courseId, input) });
}

export function useCellHistory(courseId: string, ref: string, userId: string) {
  return useQuery<HistoryEntry[]>({ queryKey: [...gradebookKey(courseId), 'history', ref, userId], queryFn: () => gradebookApi.history(courseId, ref, userId) });
}

export function usePublishItem(courseId: string) {
  const invalidate = useInvalidateGradebook(courseId);
  return useMutation<unknown, Error, { itemId: string; published: boolean }>({ mutationFn: ({ itemId, published }) => gradebookApi.publish(courseId, itemId, published), onSuccess: invalidate });
}

export function useGradebookStructure(courseId: string) {
  return useQuery<StructureView>({ queryKey: [...gradebookKey(courseId), 'structure'], queryFn: () => gradebookApi.structure(courseId) });
}

export function useClosePreview(courseId: string, categoryId: string | null, { enabled = true }: { enabled?: boolean } = {}) {
  return useQuery<ClosePreview>({ queryKey: [...gradebookKey(courseId), 'close-preview', categoryId], queryFn: () => gradebookApi.closePreview(courseId, categoryId), enabled });
}

export function useCloseCategory(courseId: string) {
  return useMutation<CloseResult, Error, { categoryId: string | null; version?: number }>({ mutationFn: ({ categoryId, version }) => gradebookApi.close(courseId, categoryId, version) });
}

export function useReopenCategory(courseId: string) {
  return useMutation<CloseResult, Error, { categoryId: string | null; reason: string; version?: number }>({ mutationFn: ({ categoryId, reason, version }) => gradebookApi.reopen(courseId, categoryId, reason, version) });
}

export function useImportGrades(courseId: string) {
  return useMutation<ImportResult, Error, { file: Blob; apply: boolean }>({ mutationFn: ({ file, apply }) => (apply ? gradebookApi.importApply(courseId, file) : gradebookApi.importPreview(courseId, file)) });
}
