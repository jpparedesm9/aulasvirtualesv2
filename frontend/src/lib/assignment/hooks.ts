'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import { useCallback } from 'react';
import { isApiError } from '@/lib/api/problem';
import { progressKey } from '@/lib/progress/api';
import { assignmentApi } from './api';
import { uploadSubmissionFile, type AssignmentUploadOptions } from './upload';
import type {
  AssignmentDto, AssignmentLimitsDto, CompletedSubmissionFile, CreateAssignmentInput, GradeInput, SubmissionDetailDto, SubmissionDto, SubmissionFilter, SubmissionPageDto,
  SubmitInput, UpdateAssignmentInput,
} from './types';

/** Raíz de las consultas de las tareas de un curso. */
export const assignmentRootKey = (courseId: string) => ['assignment', courseId] as const;
/** La tarea tal como la ve quien pregunta; de aquí cuelga todo lo de esa tarea (invalidarla refresca entregas y detalle). */
export const assignmentKey = (courseId: string, itemId: string) => ['assignment', courseId, itemId] as const;
export const submissionsKey = (courseId: string, itemId: string, status: SubmissionFilter | null, group: string | null = null) => [...assignmentKey(courseId, itemId), 'submissions', status ?? 'ALL', group ?? 'ALL'] as const;
export const submissionDetailKey = (courseId: string, itemId: string, userId: string) => [...assignmentKey(courseId, itemId), 'submission', userId] as const;

/** La tarea cambió (configuración o entrega): refresca la tarea, el material del curso (título, orden) y el progreso (el servidor completa el ítem al entregar). */
const refreshAll = (qc: QueryClient, courseId: string, itemId?: string) => Promise.all([
  qc.invalidateQueries({ queryKey: itemId ? assignmentKey(courseId, itemId) : assignmentRootKey(courseId) }),
  qc.invalidateQueries({ queryKey: ['material', courseId] }),
  qc.invalidateQueries({ queryKey: progressKey(courseId) }),
]);

/** Tope por archivo que el servidor aceptará al configurar una tarea (para el diálogo del docente). Casi inmutable: se relee poco. */
export function useAssignmentLimits(courseId: string, enabled = true) {
  return useQuery<AssignmentLimitsDto>({
    queryKey: [...assignmentRootKey(courseId), 'limits'] as const, queryFn: () => assignmentApi.limits(courseId), enabled, staleTime: 5 * 60_000, retry: false,
  });
}

export function useAssignment(courseId: string, itemId: string, enabled = true) {
  return useQuery<AssignmentDto>({ queryKey: assignmentKey(courseId, itemId), queryFn: () => assignmentApi.get(courseId, itemId), enabled });
}

/** Entregar o reemplazar mi entrega. */
export function useSubmit(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<SubmissionDto, Error, SubmitInput>({
    mutationFn: (input) => assignmentApi.submit(courseId, itemId, input),
    onSuccess: () => refreshAll(qc, courseId, itemId),
    // La ventana o la calificación cambiaron desde que se cargó la tarea: se vuelve a leer para que la pantalla refleje el estado real.
    onError: (e) => { if (isApiError(e) && (e.code === 'ASSIGNMENT_CLOSED' || e.code === 'ASSIGNMENT_LOCKED')) void qc.invalidateQueries({ queryKey: assignmentKey(courseId, itemId) }); },
  });
}

export function useCreateAssignment(courseId: string) {
  const qc = useQueryClient();
  return useMutation<AssignmentDto, Error, { sectionId: string; input: CreateAssignmentInput }>({
    mutationFn: ({ sectionId, input }) => assignmentApi.create(courseId, sectionId, input),
    onSuccess: () => refreshAll(qc, courseId),
  });
}

export function useUpdateAssignment(courseId: string, itemId: string) {
  const qc = useQueryClient();
  return useMutation<AssignmentDto, Error, UpdateAssignmentInput>({
    mutationFn: (input) => assignmentApi.update(courseId, itemId, input),
    onSuccess: () => refreshAll(qc, courseId, itemId),
  });
}

/** Panel de entregas del docente: una página por cursor; `status` nulo = todas; `group` (id de paralelo o `none`) nulo = todos. */
export function useSubmissions(courseId: string, itemId: string, status: SubmissionFilter | null = null, enabled = true, group: string | null = null) {
  return useInfiniteQuery<SubmissionPageDto, Error, { pages: SubmissionPageDto[]; pageParams: (string | null)[] }, ReturnType<typeof submissionsKey>, string | null>({
    queryKey: submissionsKey(courseId, itemId, status, group),
    queryFn: ({ pageParam }) => assignmentApi.submissions(courseId, itemId, status, pageParam, undefined, group),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
    enabled,
  });
}

export function useSubmissionDetail(courseId: string, itemId: string, userId: string | null) {
  return useQuery<SubmissionDetailDto>({
    queryKey: submissionDetailKey(courseId, itemId, userId ?? ''),
    queryFn: () => assignmentApi.submission(courseId, itemId, userId!),
    enabled: userId !== null,
  });
}

/** Calificar o recalificar: refresca la tarea (pendientes por calificar), el panel y el detalle. */
export function useGrade(courseId: string, itemId: string, userId: string) {
  const qc = useQueryClient();
  return useMutation<SubmissionDto, Error, GradeInput>({
    mutationFn: (input) => assignmentApi.grade(courseId, itemId, userId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: assignmentKey(courseId, itemId) }),
  });
}

/** Devolver la entrega al estudiante (quita la nota y la desbloquea). */
export function useReturn(courseId: string, itemId: string, userId: string) {
  const qc = useQueryClient();
  return useMutation<SubmissionDto, Error, void>({
    mutationFn: () => assignmentApi.returnSubmission(courseId, itemId, userId),
    onSuccess: () => qc.invalidateQueries({ queryKey: assignmentKey(courseId, itemId) }),
  });
}

/** Subida de un archivo de mi entrega (ticket → S3 → cerrar). Estable entre renders mientras no cambie la tarea. */
export function useAssignmentUpload(courseId: string, itemId: string) {
  return useCallback((file: File, options?: AssignmentUploadOptions): Promise<CompletedSubmissionFile> => uploadSubmissionFile(courseId, itemId, file, options), [courseId, itemId]);
}
