'use client';
import { keepPreviousData, useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import { useCallback } from 'react';
import { gradebookApi, gradingApi, myGradesApi, structureApi } from './api';
import type {
  CellValue, ClosePreview, CloseResult, CourseSettings, CourseSettingsInput, ExemptInput, GradeInput, GradingScheme, GradingSchemeInput, GradingTemplate, GridCell, GridFilter,
  GridView, HistoryEntry, ImportResult, MyCourseGrade, MyGrades, PeriodCloseResult, StructureView,
} from './types';

/**
 * Function: gradebookKey
 *
 * De aquí cuelga todo lo del libro de un curso (invalidarla vuelve a leer la cuadrícula, la estructura y las vistas previas).
 */
export const gradebookKey = (courseId: string) => ['gradebook', courseId] as const;
export const gradebookGridKey = (courseId: string, f: GridFilter) => [...gradebookKey(courseId), 'grid', f.group, f.q.trim(), f.page] as const;

/**
 * Function: useGradebookGrid
 *
 * Al cambiar de página o de filtro se sigue viendo la anterior hasta que llega la nueva (sin parpadeo de la cuadrícula).
 */
export function useGradebookGrid(courseId: string, filter: GridFilter) {
  return useQuery<GridView>({ queryKey: gradebookGridKey(courseId, filter), queryFn: () => gradebookApi.grid(courseId, filter), placeholderData: keepPreviousData });
}

/**
 * Function: useInvalidateGradebook
 *
 * Tras escribir una celda se vuelve a leer: cambian los totales y la versión.
 */
export function useInvalidateGradebook(courseId: string) {
  const qc = useQueryClient();
  return useCallback(() => qc.invalidateQueries({ queryKey: gradebookKey(courseId) }), [qc, courseId]);
}

const EMPTY: GridCell = { state: 'PENDING', points: null, label: null, exemptReason: null, closed: false, maxAtClose: null, changedAfterClose: false, version: null };

/**
 * Function: patchCachedCell
 *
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

export const gradebookStructureKey = (courseId: string) => [...gradebookKey(courseId), 'structure'] as const;

export function useGradebookStructure(courseId: string) {
  return useQuery<StructureView>({ queryKey: gradebookStructureKey(courseId), queryFn: () => gradebookApi.structure(courseId) });
}

/**
 * Function: useStructureWrite
 *
 * Una escritura de la estructura (`write` llama a `structureApi`). La respuesta es la estructura nueva: se pone en caché tal cual (con las
 * versiones nuevas, para que la siguiente escritura no choque consigo misma) y se vuelve a leer el resto del libro (cuadrícula, ajustes del
 * curso: la versión de la raíz puede haber cambiado).
 */
export function useStructureWrite(courseId: string) {
  const qc = useQueryClient();
  return useMutation<StructureView, Error, () => Promise<StructureView>>({
    mutationFn: (write) => write(),
    onSuccess: (view) => {
      qc.setQueryData(gradebookStructureKey(courseId), view);
      void qc.invalidateQueries({ queryKey: gradebookKey(courseId), predicate: (q) => q.queryKey[2] !== 'structure' });
    },
  });
}

export const courseSettingsKey = (courseId: string) => [...gradebookKey(courseId), 'settings'] as const;

export function useCourseSettings(courseId: string) {
  return useQuery<CourseSettings>({ queryKey: courseSettingsKey(courseId), queryFn: () => structureApi.settings(courseId) });
}

/**
 * Function: useSaveCourseSettings
 *
 * Guardar la escala y la nota mínima cambia la versión de la raíz: se vuelve a leer todo el libro (también la estructura).
 */
export function useSaveCourseSettings(courseId: string) {
  const qc = useQueryClient();
  return useMutation<CourseSettings, Error, CourseSettingsInput>({
    mutationFn: (input) => structureApi.saveSettings(courseId, input),
    onSuccess: (saved) => {
      qc.setQueryData(courseSettingsKey(courseId), saved);
      void qc.invalidateQueries({ queryKey: gradebookKey(courseId), predicate: (q) => q.queryKey[2] !== 'settings' });
    },
  });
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

/** «Mis notas» de un curso; `initial`: lo que ya leyó la página en el servidor. */
export function useMyGrades(courseId: string, initial?: MyGrades) {
  return useQuery<MyGrades>({ queryKey: [...gradebookKey(courseId), 'me'], queryFn: () => myGradesApi.course(courseId), initialData: initial });
}

export function useMyCoursesGrades() {
  return useQuery<MyCourseGrade[]>({ queryKey: ['gradebook', 'me'], queryFn: myGradesApi.all });
}

export const gradingTemplateKey = ['grading', 'template'] as const;

/** El esquema se lee en el servidor con la página; guardar devuelve el normalizado. */
export function useSaveGradingScheme() {
  return useMutation<GradingScheme, Error, GradingSchemeInput>({ mutationFn: gradingApi.saveScheme });
}

export function useGradingTemplate({ initial, enabled = true }: { initial?: GradingTemplate; enabled?: boolean } = {}) {
  return useQuery<GradingTemplate>({ queryKey: gradingTemplateKey, queryFn: gradingApi.template, initialData: initial, enabled });
}

/** La respuesta trae los ids asignados a los nodos nuevos: se pone en caché tal cual. */
export function useSaveGradingTemplate() {
  const qc = useQueryClient();
  return useMutation<GradingTemplate, Error, GradingTemplate>({ mutationFn: gradingApi.saveTemplate, onSuccess: (saved) => qc.setQueryData(gradingTemplateKey, saved) });
}

export function useCloseBlockInPeriod() {
  return useMutation<PeriodCloseResult, Error, { periodId: string; templateBlockId: string }>({ mutationFn: ({ periodId, templateBlockId }) => gradingApi.closeBlockInPeriod(periodId, templateBlockId) });
}
