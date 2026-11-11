import { api } from '@/lib/api/client';
import type {
  AssignmentDto, AssignmentLimitsDto, AssignmentUploadRequest, AssignmentUploadTicket, CompletedSubmissionFile, CreateAssignmentInput, GradeInput, SubmissionDetailDto,
  SubmissionDto, SubmissionFilter, SubmissionPageDto, SubmitInput, UpdateAssignmentInput,
} from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/assignments`;
const one = (courseId: string, itemId: string) => `${base(courseId)}/${enc(itemId)}`;

function query(params: Record<string, string | number | null | undefined>): string {
  const q = Object.entries(params).filter(([, v]) => v !== null && v !== undefined && v !== '').map(([k, v]) => `${k}=${enc(String(v))}`).join('&');
  return q ? `?${q}` : '';
}

/** Cliente de las tareas (a través del BFF: `/bff/tenant/courses/{courseId}/assignments/…`). */
export const assignmentApi = {
  limits: (courseId: string) => api.get<AssignmentLimitsDto>(`${base(courseId)}/limits`),
  get: (courseId: string, itemId: string) => api.get<AssignmentDto>(one(courseId, itemId)),
  create: (courseId: string, sectionId: string, input: CreateAssignmentInput) => api.post<AssignmentDto>(`${base(courseId)}/sections/${enc(sectionId)}`, input),
  /** Las fechas viajan SIEMPRE (obligatorias en el tipo): en el PATCH del backend una fecha ausente equivale a null (sin fecha). */
  update: (courseId: string, itemId: string, { openAt, dueAt, cutoffAt, ...rest }: UpdateAssignmentInput) =>
    api.patch<AssignmentDto>(one(courseId, itemId), { ...rest, openAt, dueAt, cutoffAt }),
  submit: (courseId: string, itemId: string, { text, linkUrl, assetIds }: SubmitInput) =>
    api.put<SubmissionDto>(`${one(courseId, itemId)}/submission`, { text: text ?? null, linkUrl: linkUrl ?? null, assetIds }),
  requestUpload: (courseId: string, itemId: string, body: AssignmentUploadRequest) => api.post<AssignmentUploadTicket>(`${one(courseId, itemId)}/attachments`, body),
  completeUpload: (courseId: string, itemId: string, assetId: string) => api.post<CompletedSubmissionFile>(`${one(courseId, itemId)}/attachments/${enc(assetId)}/complete`),
  submissions: (courseId: string, itemId: string, status: SubmissionFilter | null, cursor?: string | null, limit?: number, group?: string | null) =>
    api.get<SubmissionPageDto>(`${one(courseId, itemId)}/submissions${query({ status, cursor, limit, group })}`),
  submission: (courseId: string, itemId: string, userId: string) => api.get<SubmissionDetailDto>(`${one(courseId, itemId)}/submissions/${enc(userId)}`),
  grade: (courseId: string, itemId: string, userId: string, { points, feedback }: GradeInput) =>
    api.put<SubmissionDto>(`${one(courseId, itemId)}/submissions/${enc(userId)}/grade`, { points, feedback: feedback ?? null }),
  returnSubmission: (courseId: string, itemId: string, userId: string) => api.delete<SubmissionDto>(`${one(courseId, itemId)}/submissions/${enc(userId)}/grade`),
};
