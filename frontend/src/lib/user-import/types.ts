/**
 * File: user-import/types.ts
 *
 * Contract of the bulk user upload: preview and import job.
 */

/**
 * Type: PreviewOutcome
 *
 * What would happen to a row in the preview: new account, an account that already exists (it is only assigned) or error.
 */
export type PreviewOutcome = 'CREATE' | 'EXISTING' | 'ERROR';

/**
 * Interface: PreviewRow
 *
 * A row of the preview; `problems` and `notes` are keys (`userImport.problems.<key>`, `userImport.notes.<key>`).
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
 * `freeSeats` null = the plan has no cap; `fits` = the new accounts fit in the currently free seats.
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
 * An upload job. `welcomesDelivered` are the welcomes handed to the mail service (not «received»); `error` is a key of
 * `userImport.problems` (e.g. `launcher-gone`) when the job ends in `FAILED`.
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
 * A job is still running while it is `PENDING` or `RUNNING`.
 */
export const isActiveImport = (s: ImportStatus) => s === 'PENDING' || s === 'RUNNING';
