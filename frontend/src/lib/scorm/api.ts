import { api } from '@/lib/api/client';
import type { UploadTicket } from '@/lib/api/types';
import { fetchScormAvailability } from './availability';
import type { CreateScormInput, PersonDetail, PersonPage, ResultFilter, ScormActivity, ScormCreated, ScormMe, ScormPackage, ScormPatch } from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/scorm`;
const itemPath = (courseId: string, itemId: string) => `${base(courseId)}/${enc(itemId)}`;
const resultsPath = (courseId: string, itemId: string) => `${itemPath(courseId, itemId)}/results`;

function query(params: Record<string, string | null | undefined>): string {
  const q = Object.entries(params).filter(([, v]) => v !== null && v !== undefined && v !== '').map(([k, v]) => `${k}=${enc(v!)}`).join('&');
  return q ? `?${q}` : '';
}

/** Cliente de las actividades SCORM (BFF: `/bff/tenant/courses/{courseId}/scorm/…`). El lanzamiento y el guardado los añade el reproductor. */
export const scormApi = {
  /** Hay origen de contenido y clave de firma: sin ellos «Paquete SCORM» no se ofrece. */
  availability: fetchScormAvailability,
  /** En borrador, en la sección; sin `block`, en «Recursos de aprendizaje». */
  create: (courseId: string, sectionId: string, input: CreateScormInput) => api.post<ScormCreated>(`${base(courseId)}/sections/${enc(sectionId)}`, input),
  /** Solo el personal; un estudiante recibe 404. */
  get: (courseId: string, itemId: string) => api.get<ScormActivity>(itemPath(courseId, itemId)),
  /** Solo lo enviado cambia; `null` quita un valor opcional (422 `errors:[{field,reason}]`). */
  update: (courseId: string, itemId: string, patch: ScormPatch) => api.patch<ScormActivity>(itemPath(courseId, itemId), patch),
  /** 409 `CONFLICT` `reason=processing` con un reemplazo en proceso. */
  requestUpload: (courseId: string, itemId: string, body: { filename: string; contentType: string; sizeBytes: number }) =>
    api.post<UploadTicket>(`${itemPath(courseId, itemId)}/package/upload`, body),
  /** Cierra la subida: el paquete queda `PROCESSING` (vigente o reemplazo). */
  completeUpload: (courseId: string, itemId: string, assetId: string) => api.post<ScormPackage>(`${itemPath(courseId, itemId)}/package/${enc(assetId)}/complete`),

  /** La vista del estudiante. */
  me: (courseId: string, itemId: string) => api.get<ScormMe>(`${itemPath(courseId, itemId)}/me`),
};

/** Resultados del personal (BFF: `…/scorm/{itemId}/results/…`). Nada se cachea en el servidor. */
export const scormResultsApi = {
  /** Personas que ve quien mira, por nombre (`cursor`: el `nextCursor` anterior). */
  people: (courseId: string, itemId: string, { group, state }: ResultFilter, cursor?: string | null) =>
    api.get<PersonPage>(`${resultsPath(courseId, itemId)}/people${query({ group, state, cursor })}`),
  person: (courseId: string, itemId: string, userId: string) => api.get<PersonDetail>(`${resultsPath(courseId, itemId)}/people/${enc(userId)}`),
  /** `course:update`; devuelve cuántos intentos se borraron. */
  deleteAttempts: (courseId: string, itemId: string, userId: string) => api.delete<{ deleted: number }>(`${resultsPath(courseId, itemId)}/people/${enc(userId)}/attempts`),
};

/** Enlace de descarga del CSV (por el BFF, con la sesión por cookie), como el del cuestionario y el calificador. */
export const scormCsvUrl = (courseId: string, itemId: string, group: string | null) => `/bff/${resultsPath(courseId, itemId)}/export.csv${query({ group })}`;
