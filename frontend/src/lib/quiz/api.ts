import { api } from '@/lib/api/client';
import type { UploadTicket } from '@/lib/api/types';
import type {
  BankCategory, CopyInput, CopyResult, CopySource, DeletedQuestion, ImportConfirmInput, ImportPreview, ImportResult, QuestionDto, QuestionFilter, QuestionImage,
  QuestionImageUploadRequest, QuestionInput, QuestionPage,
} from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/question-bank`;

function query(params: Record<string, string | null | undefined>): string {
  const q = Object.entries(params).filter(([, v]) => v !== null && v !== undefined && v !== '').map(([k, v]) => `${k}=${enc(v!)}`).join('&');
  return q ? `?${q}` : '';
}

/** Cliente del banco de preguntas de un curso (a través del BFF: `/bff/tenant/courses/{courseId}/question-bank/…`; `course:update`). */
export const bankApi = {
  /** La primera lectura crea «General» si el curso admite escrituras. */
  categories: (courseId: string) => api.get<BankCategory[]>(`${base(courseId)}/categories`),
  createCategory: (courseId: string, name: string) => api.post<BankCategory>(`${base(courseId)}/categories`, { name }),
  renameCategory: (courseId: string, id: string, name: string) => api.patch<BankCategory>(`${base(courseId)}/categories/${enc(id)}`, { name }),
  /** Solo vacía: si no, 422 `category=notEmpty` (o `inUse` si la usa una casilla al azar). */
  deleteCategory: (courseId: string, id: string) => api.delete<void>(`${base(courseId)}/categories/${enc(id)}`),

  questions: (courseId: string, { category, type, q }: QuestionFilter = {}, cursor?: string | null) =>
    api.get<QuestionPage>(`${base(courseId)}/questions${query({ category, type, q: q?.trim(), cursor })}`),
  question: (courseId: string, id: string) => api.get<QuestionDto>(`${base(courseId)}/questions/${enc(id)}`),
  createQuestion: (courseId: string, input: QuestionInput) => api.post<QuestionDto>(`${base(courseId)}/questions`, input),
  /** Sube la versión; con `asNew` deja la original intacta y crea otra pregunta. */
  updateQuestion: (courseId: string, id: string, input: QuestionInput, asNew = false) =>
    api.put<QuestionDto>(`${base(courseId)}/questions/${enc(id)}${asNew ? '?asNew=true' : ''}`, input),
  /** Si un cuestionario la usa, el servidor la archiva en vez de borrarla (`archived: true`). */
  deleteQuestion: (courseId: string, id: string) => api.delete<DeletedQuestion>(`${base(courseId)}/questions/${enc(id)}`),

  requestImageUpload: (courseId: string, body: QuestionImageUploadRequest) => api.post<UploadTicket>(`${base(courseId)}/images`, body),
  completeImage: (courseId: string, assetId: string) => api.post<QuestionImage>(`${base(courseId)}/images/${enc(assetId)}/complete`),

  /** Los demás cursos donde quien llama tiene `course:update`. */
  copySources: (courseId: string) => api.get<CopySource[]>(`${base(courseId)}/copy-sources`),
  copy: (courseId: string, input: CopyInput) => api.post<CopyResult>(`${base(courseId)}/copy`, input),

  /** Moodle XML o GIFT en `multipart/form-data` (campo `file`); no escribe nada en el banco. */
  importPreview: (courseId: string, file: File) => {
    const form = new FormData();
    form.append('file', file);
    return api.post<ImportPreview>(`${base(courseId)}/import/preview`, form);
  },
  importConfirm: (courseId: string, input: ImportConfirmInput) => api.post<ImportResult>(`${base(courseId)}/import/confirm`, input),
};
