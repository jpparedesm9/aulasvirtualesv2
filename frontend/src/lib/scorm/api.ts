import { api, apiFetch } from '@/lib/api/client';
import type { UploadTicket } from '@/lib/api/types';
import { fetchScormAvailability } from './availability';
import type {
  CommitBody, CommitResult, CreateScormInput, LaunchView, PersonDetail, PersonPage, ResultFilter, ScormActivity, ScormCreated, ScormMe, ScormPackage, ScormPatch,
} from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/scorm`;
const itemPath = (courseId: string, itemId: string) => `${base(courseId)}/${enc(itemId)}`;
const resultsPath = (courseId: string, itemId: string) => `${itemPath(courseId, itemId)}/results`;
const scosPath = (courseId: string, itemId: string, attemptId: string) => `${itemPath(courseId, itemId)}/attempts/${enc(attemptId)}/scos`;

function query(params: Record<string, string | null | undefined>): string {
  const q = Object.entries(params).filter(([, v]) => v !== null && v !== undefined && v !== '').map(([k, v]) => `${k}=${enc(v!)}`).join('&');
  return q ? `?${q}` : '';
}

/** Cliente de las actividades SCORM (BFF: `/bff/tenant/courses/{courseId}/scorm/…`). */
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

  /**
   * Abre el reproductor: retoma el intento sin terminar, crea uno (`newAttempt`, o el primero) o abre el último en revisión; el personal,
   * en vista previa. Cada llamada firma un token nuevo (el reproductor lanza en cada montaje).
   */
  launch: (courseId: string, itemId: string, { newAttempt = false }: { newAttempt?: boolean } = {}) =>
    api.post<LaunchView>(`${itemPath(courseId, itemId)}/launch`, newAttempt ? { newAttempt: true } : {}),
  /**
   * Guarda un `commit` de un módulo (409 `SCORM_STALE_COMMIT` con `{seq, cmi}` si el `seq` no supera el guardado). Sin llevar a /login
   * con la sesión caída: el autoguardado conserva la copia y reintenta (la pantalla no debe perder el contenido).
   */
  commit: (courseId: string, itemId: string, attemptId: string, scoId: string, body: CommitBody) =>
    apiFetch<CommitResult>(`${scosPath(courseId, itemId, attemptId)}/${enc(scoId)}`, { method: 'PUT', body, redirectOn401: false }),
};

/** URL del `PUT` de un intento sin el módulo (por el BFF), para el `fetch` con `keepalive` al cerrar la pestaña. */
export const scormCommitUrl = (courseId: string, itemId: string, attemptId: string) => `/bff/${scosPath(courseId, itemId, attemptId)}`;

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
