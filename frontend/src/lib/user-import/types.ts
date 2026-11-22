/**
 * File: user-import/types.ts
 *
 * Contrato de la carga masiva de usuarios: vista previa y trabajo de importación.
 */

/**
 * Type: PreviewOutcome
 *
 * Lo que pasaría con una fila en la vista previa: cuenta nueva, cuenta que ya existe (solo se asigna) o error.
 */
export type PreviewOutcome = 'CREATE' | 'EXISTING' | 'ERROR';

/**
 * Interface: PreviewRow
 *
 * Una fila de la vista previa; `problems` y `notes` son claves (`userImport.problems.<clave>`, `userImport.notes.<clave>`).
 */
export interface PreviewRow {
  line: number;
  email: string | null;
  username: string | null;
  outcome: PreviewOutcome;
  problems: string[];
  notes: string[];
}

/**
 * Interface: PreviewSummary
 *
 * `freeSeats` nulo = el plan no tiene tope; `fits` = las cuentas nuevas caben en los cupos libres de ahora.
 */
export interface PreviewSummary {
  newAccounts: number;
  existingAccounts: number;
  assignments: number;
  errorRows: number;
  freeSeats: number | null;
  fits: boolean;
}

export interface ImportPreview { rows: PreviewRow[]; summary: PreviewSummary }

export type ImportStatus = 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED';

/**
 * Interface: UserImportJob
 *
 * Un trabajo de carga. `welcomesDelivered` son las bienvenidas entregadas al servicio de correo (no «recibidas»); `error` es una clave de
 * `userImport.problems` (p. ej. `launcher-gone`) cuando el trabajo termina en `FAILED`.
 */
export interface UserImportJob {
  id: string;
  status: ImportStatus;
  sendWelcome: boolean;
  totalRows: number;
  totalPeople: number;
  processedPeople: number;
  createdCount: number;
  existingCount: number;
  errorRows: number;
  welcomesQueued: number;
  welcomesDelivered: number;
  welcomesFailed: number;
  createdBy: string;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  error: string | null;
}

/**
 * Function: isActiveImport
 *
 * Un trabajo sigue en marcha mientras está `PENDING` o `RUNNING`.
 */
export const isActiveImport = (s: ImportStatus) => s === 'PENDING' || s === 'RUNNING';
