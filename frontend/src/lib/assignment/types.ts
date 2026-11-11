// DTOs de las tareas: espejo de `assignment.internal.AssignmentViews` y de los cuerpos de `web.AssignmentRequests` (fechas ISO, puntos como número).
import type { ItemBlock } from '@/lib/api/types';

/** Ventana de entrega evaluada por el servidor (`AssignmentRules.Window`). */
export type AssignmentWindow = 'NOT_OPEN' | 'OPEN' | 'LATE' | 'CLOSED';
/** Estado de una fila del panel de entregas. */
export type SubmissionStatus = 'NOT_SUBMITTED' | 'SUBMITTED' | 'LATE' | 'GRADED';
/** Filtro del listado de entregas: un estado exacto o `pending` (entregadas sin calificar: SUBMITTED o LATE). */
export type SubmissionFilter = SubmissionStatus | 'pending';

/** `AssignmentViews.FileView`. */
export interface SubmissionFileDto { assetId: string; filename: string; contentType: string; sizeBytes: number }

/** `AssignmentViews.SubmissionView`: la entrega con su calificación (nula mientras no se califica). */
export interface SubmissionDto {
  id: string; userId: string; text: string | null; linkUrl: string | null; files: SubmissionFileDto[];
  submittedAt: string | null; updatedAt: string | null; late: boolean;
  points: number | null; feedback: string | null; gradedAt: string | null;
}

/**
 * `AssignmentViews.AssignmentView`. `submission` es la de quien pregunta (nula si no entregó o si puede calificar); `canEdit`: configura la tarea (`course:update`); `canGrade`: califica (`assignment:grade`); `pendingToGrade` solo para quien califica.
 * `readOnly`: el periodo del curso está cerrado; no se entrega, califica ni configura (`canEdit` y `canGrade` no bajan: la interfaz mira `readOnly`).
 */
export interface AssignmentDto {
  itemId: string; sectionId: string; title: string; instructions: string;
  acceptFiles: boolean; acceptText: boolean; acceptLink: boolean;
  maxFiles: number; maxFileBytes: number; maxWords: number | null;
  openAt: string | null; dueAt: string | null; cutoffAt: string | null; maxPoints: number;
  window: AssignmentWindow; canEdit: boolean; canGrade: boolean; submission: SubmissionDto | null; pendingToGrade: number | null; readOnly: boolean;
}

/** `AssignmentViews.SubmissionRow`. */
export interface SubmissionRowDto { userId: string; displayName: string; status: SubmissionStatus; submittedAt: string | null; points: number | null }
/** `AssignmentViews.SubmissionPage`; `nextCursor` nulo en la última. */
export interface SubmissionPageDto { items: SubmissionRowDto[]; nextCursor: string | null }
/** `AssignmentViews.FileDownload`: `url` prefirmada de corta vigencia. */
export interface FileDownloadDto { assetId: string; filename: string; sizeBytes: number; url: string }
/** `AssignmentViews.SubmissionDetail`. */
export interface SubmissionDetailDto { submission: SubmissionDto; displayName: string; files: FileDownloadDto[] }

/** `AssignmentService.Limits`: el tope efectivo por archivo de entrega (solo quien edita el curso). */
export interface AssignmentLimitsDto { maxFileBytes: number }

/** `AssignmentRequests.Create`: al menos un tipo de entrega, `openAt ≤ dueAt ≤ cutoffAt`, `maxPoints` en (0, 1000]. */
export interface CreateAssignmentInput {
  title: string; instructions: string; acceptFiles: boolean; acceptText: boolean; acceptLink: boolean;
  maxFiles?: number | null; maxFileBytes?: number | null; maxWords?: number | null;
  openAt?: string | null; dueAt?: string | null; cutoffAt?: string | null; maxPoints: number;
  /** Apartado de la unidad; ausente = el que decide el backend. */
  block?: ItemBlock;
}
/** `AssignmentRequests.Update`: lo ausente/nulo no cambia (en `maxWords`, `0` quita el límite); las fechas se reemplazan SIEMPRE (nula = sin fecha). */
export interface UpdateAssignmentInput {
  title?: string; instructions?: string; acceptFiles?: boolean; acceptText?: boolean; acceptLink?: boolean;
  maxFiles?: number | null; maxFileBytes?: number | null; maxWords?: number | null;
  /** Obligatorias: el PATCH las reemplaza siempre, así que quien llama pasa los valores actuales (nulo = sin fecha). */
  openAt: string | null; dueAt: string | null; cutoffAt: string | null; maxPoints?: number;
}
/** `AssignmentRequests.Submit`: texto, enlace https y/o los assets ya subidos (en orden). */
export interface SubmitInput { text?: string | null; linkUrl?: string | null; assetIds: string[] }
/** `AssignmentRequests.Grade`: `0 ≤ points ≤ maxPoints`, a lo más dos decimales. */
export interface GradeInput { points: number; feedback?: string | null }
/** `AssignmentRequests.RequestUpload`. */
export interface AssignmentUploadRequest { filename: string; contentType: string; sizeBytes: number }
/** `UploadTicket` del almacenamiento (igual que el de los adjuntos del foro). */
export interface AssignmentUploadTicket { assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
/** `AssignmentUploadService.Completed`. */
export interface CompletedSubmissionFile { assetId: string; filename: string; contentType: string; sizeBytes: number }
