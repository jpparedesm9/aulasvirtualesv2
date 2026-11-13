'use client';
import { keepPreviousData, useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import { useCallback } from 'react';
import { gradebookApi } from './api';
import type { CellValue, ClosePreview, CloseResult, ExemptInput, GradeInput, GridCell, GridFilter, GridView, HistoryEntry, ImportResult, StructureView } from './types';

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
  return useCallback(() => qc.invalidateQueries({ queryKey: gradebookKey(courseId) }), [qc, courseId]);
}

const EMPTY: GridCell = { state: 'PENDING', points: null, label: null, exemptReason: null, closed: false, maxAtClose: null, changedAfterClose: false, version: null };

/**
 * Pone en la cuadrícula en caché lo que devolvió una escritura (sobre todo la versión nueva), antes de que llegue la relectura: así una
 * segunda edición rápida de la misma celda no manda la versión vieja y choca con la propia escritura. `grade`: el valor escrito (manual o
 * cualitativo); `exempt`: solo la exoneración (el valor de una tarea no viene en la respuesta y lo trae la relectura).
 */
export function patchCachedCell(qc: QueryClient, courseId: string, v: CellValue, kind: 'grade' | 'exempt') {
  qc.setQueriesData<GridView>({ queryKey: [...gradebookKey(courseId), 'grid'] }, (old) => {
    if (!old) return old;
    return {
      ...old,
      rows: old.rows.map((r) => {
        if (r.userId !== v.userId) return r;
        const cur = r.cells[v.ref] ?? EMPTY;
        const valued = (c: { points: number | null; label: string | null }) => (c.points !== null || c.label !== null ? 'GRADED' : 'PENDING');
        const next: GridCell = kind === 'grade'
          ? { ...cur, points: v.points, label: v.label, state: v.exempt ? 'EXEMPT' : valued(v), version: v.version }
          : { ...cur, exemptReason: v.exempt ? v.reason : null, state: v.exempt ? 'EXEMPT' : cur.state === 'EXEMPT' ? valued(cur) : cur.state, version: v.version };
        return { ...r, cells: { ...r.cells, [v.ref]: next } };
      }),
    };
  });
}

export function useGradeCell(courseId: string) {
  const qc = useQueryClient();
  return useMutation<CellValue, Error, GradeInput>({ mutationFn: (input) => gradebookApi.grade(courseId, input), onSuccess: (v) => patchCachedCell(qc, courseId, v, 'grade') });
}

export function useExemptCell(courseId: string) {
  const qc = useQueryClient();
  return useMutation<CellValue, Error, ExemptInput>({ mutationFn: (input) => gradebookApi.exempt(courseId, input), onSuccess: (v) => patchCachedCell(qc, courseId, v, 'exempt') });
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
