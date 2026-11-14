import { api } from '@/lib/api/client';
import type { UploadTicket } from '@/lib/api/types';
import type {
  AnswerInput, AttemptDto, BankCategory, CopyInput, CopyResult, CopySource, CreateQuizInput, DeletedQuestion, ImportConfirmInput, ImportPreview, ImportResult, OverrideInput, QuestionDto,
  QuestionFilter, QuestionImage, QuestionImageUploadRequest, QuestionInput, QuestionPage, QuizDto, QuizMe, QuizOverride, QuizPatch, SlotInput, StartedAttempt, StructureDto,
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

const quizBase = (courseId: string) => `tenant/courses/${enc(courseId)}/quizzes`;
const quizPath = (courseId: string, itemId: string) => `${quizBase(courseId)}/${enc(itemId)}`;
const attemptPath = (courseId: string, itemId: string, attemptId: string) => `${quizPath(courseId, itemId)}/attempts/${enc(attemptId)}`;

/** Cliente del cuestionario (BFF: `/bff/tenant/courses/{courseId}/quizzes/…`). */
export const quizApi = {
  /** En borrador, en la sección; sin `block`, en «Evaluación». */
  create: (courseId: string, sectionId: string, input: CreateQuizInput) => api.post<QuizDto>(`${quizBase(courseId)}/sections/${enc(sectionId)}`, input),
  /** Solo el personal (lleva la clave); un estudiante recibe 404. */
  get: (courseId: string, itemId: string) => api.get<QuizDto>(quizPath(courseId, itemId)),
  update: (courseId: string, itemId: string, patch: QuizPatch) => api.patch<QuizDto>(quizPath(courseId, itemId), patch),

  structure: (courseId: string, itemId: string) => api.get<StructureDto>(`${quizPath(courseId, itemId)}/structure`),
  /** 409 `QUIZ_STRUCTURE_LOCKED` tras el primer intento real. */
  saveStructure: (courseId: string, itemId: string, slots: SlotInput[]) => api.put<StructureDto>(`${quizPath(courseId, itemId)}/structure`, slots),

  overrides: (courseId: string, itemId: string) => api.get<QuizOverride[]>(`${quizPath(courseId, itemId)}/overrides`),
  /** Crea o reemplaza entera la excepción; lo que no viene se hereda. */
  saveOverride: (courseId: string, itemId: string, userId: string, input: OverrideInput) =>
    api.put<QuizOverride>(`${quizPath(courseId, itemId)}/overrides/${enc(userId)}`, input),
  deleteOverride: (courseId: string, itemId: string, userId: string) => api.delete<void>(`${quizPath(courseId, itemId)}/overrides/${enc(userId)}`),

  /** La vista del estudiante; también envía un intento vencido. */
  me: (courseId: string, itemId: string) => api.get<QuizMe>(`${quizPath(courseId, itemId)}/me`),
  /** Empieza (201) o retoma (200) el intento. */
  start: (courseId: string, itemId: string, password?: string) =>
    api.post<StartedAttempt>(`${quizPath(courseId, itemId)}/attempts`, password ? { password } : {}),
  /** Vista previa del personal: no cuenta y se borra sola. */
  preview: (courseId: string, itemId: string) => api.post<StartedAttempt>(`${quizPath(courseId, itemId)}/preview`),

  /** El intento; leer uno vencido lo envía antes de responder (llega ya en revisión). */
  attempt: (courseId: string, itemId: string, attemptId: string) => api.get<AttemptDto>(attemptPath(courseId, itemId, attemptId)),
  /** 204, o 409 `QUIZ_STALE_ANSWER` (con la respuesta y el `seq` actuales), `QUIZ_ATTEMPT_CLOSED` o `COURSE_READ_ONLY`. */
  answer: (courseId: string, itemId: string, attemptId: string, position: number, input: AnswerInput) =>
    api.put<void>(`${attemptPath(courseId, itemId, attemptId)}/answers/${position}`, input),
  flag: (courseId: string, itemId: string, attemptId: string, position: number, flagged: boolean) =>
    api.put<void>(`${attemptPath(courseId, itemId, attemptId)}/flags/${position}`, { flagged }),
  /** Idempotente: devuelve la revisión. */
  submit: (courseId: string, itemId: string, attemptId: string) => api.post<AttemptDto>(`${attemptPath(courseId, itemId, attemptId)}/submit`),
};
