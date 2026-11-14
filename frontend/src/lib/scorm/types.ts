// Actividades SCORM de un curso (backend: `scorm/internal/web/*Controller`; spec frente E entrega 3).
import type { PublicationStatus } from '@/lib/api/types';
import type { LaunchMode } from './protocol';

export type ScoreMethod = 'AVERAGE' | 'HIGHEST' | 'SUM' | 'COMPLETED_SCOS';
export const SCORE_METHODS: readonly ScoreMethod[] = ['AVERAGE', 'HIGHEST', 'SUM', 'COMPLETED_SCOS'];
/** Entre intentos (`grading.AttemptGrades.Method`). */
export type AttemptMethod = 'HIGHEST' | 'AVERAGE' | 'FIRST' | 'LAST';
export const ATTEMPT_METHODS: readonly AttemptMethod[] = ['HIGHEST', 'AVERAGE', 'FIRST', 'LAST'];
/** `ALL_SCOS`: al terminar el primer intento; `FIRST_LAUNCH`: al empezar el primer módulo. */
export type CompletionRule = 'ALL_SCOS' | 'FIRST_LAUNCH';
export const COMPLETIONS: readonly CompletionRule[] = ['ALL_SCOS', 'FIRST_LAUNCH'];

/** La configuración; `maxAttempts` nulo = ilimitados. */
export interface ScormSettings {
  openAt: string | null; closeAt: string | null; maxAttempts: number | null; scoreMethod: ScoreMethod; attemptMethod: AttemptMethod; maxPoints: number; completion: CompletionRule;
}

export type PackageStatus = 'PROCESSING' | 'READY' | 'FAILED' | 'UNAVAILABLE';
export type TocKind = 'SCO' | 'ASSET' | 'FOLDER';
/** Un nodo del índice, en preorden; `parentId` nulo en la raíz. */
export interface TocNode { id: string; parentId: string | null; title: string; kind: TocKind; position: number }

/** Un paquete: `version` `1.2`/`2004` (nula mientras procesa); `failureReason` solo con `FAILED`; `toc` vacío si no está `READY`. */
export interface ScormPackage {
  id: string; status: PackageStatus; failureReason: string | null; version: '1.2' | '2004' | null; title: string | null; unzippedBytes: number; fileCount: number;
  createdAt: string; readyAt: string | null; toc: TocNode[];
}

/** `GET /{itemId}` (solo el personal). `current`: el vigente; `replacement`: el reemplazo pendiente (en proceso o fallido). */
export interface ScormActivity {
  itemId: string; sectionId: string; title: string; status: PublicationStatus; available: boolean; settings: ScormSettings;
  current: ScormPackage | null; replacement: ScormPackage | null; attemptsCount: number; canEdit: boolean; canGrade: boolean; readOnly: boolean;
}

export interface CreateScormInput { title: string; block?: string }
export interface ScormCreated { itemId: string }

/** Ausente = sin cambio; `null` quita fechas e intentos. */
export interface ScormPatch {
  title?: string; openAt?: string | null; closeAt?: string | null; maxAttempts?: number | null; scoreMethod?: ScoreMethod; attemptMethod?: AttemptMethod; maxPoints?: number; completion?: CompletionRule;
}

export type ScormWindow = 'NOT_OPEN' | 'OPEN' | 'CLOSED';
export interface MyScormAttempt { number: number; startedAt: string; lastActivityAt: string | null; finished: boolean; grade?: number }
/** `GET /{itemId}/me`: la vista del estudiante. `grade` ausente: sin nota; `packageStatus` nulo: sin paquete. */
export interface ScormMe {
  available: boolean; window: ScormWindow; opensAt: string | null; closesAt: string | null; attemptsAllowed: number | null; attemptsUsed: number;
  canStartNew: boolean; inProgress: boolean; grade?: number; maxPoints: number; packageStatus: PackageStatus | null; attempts: MyScormAttempt[];
}

// ---- resultados del personal
export type PersonState = 'NOT_STARTED' | 'IN_PROGRESS' | 'FINISHED';
export const PERSON_STATES: readonly PersonState[] = ['NOT_STARTED', 'IN_PROGRESS', 'FINISHED'];
export interface PersonRow {
  userId: string; name: string; email: string | null; groups: string[]; state: PersonState; attempts: number; grade: number | null; totalSeconds: number; lastActivityAt: string | null;
}
/** `nextCursor` nulo al final. */
export interface PersonPage { items: PersonRow[]; nextCursor: string | null }
/** `group`: ausente = todos; `none` = sin paralelo; si no, el id del paralelo. */
export interface ResultFilter { group?: string | null; state?: PersonState | null }
export interface ScoResult { title: string; status: string; score: number | null; totalSeconds: number }
export interface AttemptResult { number: number; packageVersion: '1.2' | '2004'; startedAt: string; lastActivityAt: string | null; finished: boolean; grade: number | null; scos: ScoResult[] }
export interface PersonDetail { attempts: AttemptResult[] }

// ---- reproductor (backend `LaunchService.LaunchView`, `TrackService.CommitResult`)
// `LaunchMode` vive en `protocol.ts` (copia exacta de la contenedora).
export type { LaunchMode };
/** Estado de un módulo con seguimiento (el mismo mapeo del backend). */
export type ScoStatus = 'NOT_STARTED' | 'IN_PROGRESS' | 'COMPLETED' | 'PASSED' | 'FAILED';
/** Un nodo del índice del lanzamiento; `launchPath`: el inicio relativo al paquete (`href` con sus `parameters`), si se puede abrir. */
export interface LaunchTocNode extends TocNode { launchPath?: string }
/** Un módulo `SCO`: su `seq` guardado, el CMI de lanzamiento (plano) y su estado. */
export interface LaunchSco { seq: number; cmi: Record<string, string>; status: ScoStatus }
/**
 * `POST /{itemId}/launch`. `PREVIEW` (el personal) no trae intento ni guarda nada; `REVIEW`, un intento terminado. `playerUrl`: la
 * contenedora con el token (vale hasta `expiresAt`); `contentOrigin`: su origen; `startScoId`: el módulo por el que se empieza.
 */
export interface LaunchView {
  mode: LaunchMode; attemptId?: string; attemptNumber?: number; version: '1.2' | '2004'; playerUrl: string; contentOrigin: string; expiresAt: string;
  startScoId: string | null; toc: LaunchTocNode[]; scos: Record<string, LaunchSco>;
}
/** `PUT …/attempts/{attemptId}/scos/{scoId}`: `seq` > el guardado; `changes` los elementos CMI cambiados; `terminate` al cerrar el módulo. */
export interface CommitBody { seq: number; changes: Record<string, string>; terminate: boolean }
/** `grade`: la nota de la actividad tras guardar (ausente sin nota). */
export interface CommitResult { seq: number; attemptFinished: boolean; grade?: number }
