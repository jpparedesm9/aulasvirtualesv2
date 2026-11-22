import { saveBlob } from '@/lib/user-import/api';
import type { EnrolmentStatus, IssuedItem, ParticipantRow } from './types';

/**
 * File: certificates/csv.ts
 *
 * CSV export, generated in the browser, of the participant list and of the issued certificates. Separator «;» and BOM so that
 * Excel in Spanish opens the columns in UTF-8.
 */
const HEADER = ['nombre', 'usuario', 'paralelo', 'matricula', 'obligatorios', 'asistencia', 'nota', 'visto_bueno', 'participacion', 'aprobacion'];

/**
 * Function: cell
 *
 * A cell: whatever a spreadsheet would execute as a formula is neutralized and whatever carries «;», quotes or line breaks is quoted.
 */
function cell(value: string): string {
  const safe = /^[=+\-@\t\r]/.test(value) ? `'${value}` : value;
  return /[;"\r\n]/.test(safe) ? `"${safe.replaceAll('"', '""')}"` : safe;
}

/**
 * Function: participantsCsv
 *
 * Participant list as CSV (generated in the browser, like the users template): separated by «;» and with BOM so that Excel in Spanish
 * opens it in columns and in UTF-8. `enrolment` translates the enrollment status; participation and approval go with the status code.
 */
export function participantsCsv(rows: ParticipantRow[], enrolment: (status: EnrolmentStatus) => string): string {
  const lines = rows.map((r) => [
    r.displayName, r.username, r.groups.map((g) => g.name).join(' | '), enrolment(r.enrolmentStatus), `${r.requiredDone}/${r.requiredTotal}`,
    r.attendance.percent ?? '', r.grade?.percent ?? '', r.endorsed ? 'si' : 'no', r.participation, r.approval,
  ].map((v) => cell(String(v))).join(';'));
  return `﻿${[HEADER.join(';'), ...lines].join('\r\n')}\r\n`;
}

/**
 * Function: downloadParticipantsCsv
 *
 * Downloads the CSV from <participantsCsv> with the given name.
 */
export function downloadParticipantsCsv(rows: ParticipantRow[], enrolment: (status: EnrolmentStatus) => string, filename: string): void {
  saveBlob(new Blob([participantsCsv(rows, enrolment)], { type: 'text/csv;charset=utf-8' }), filename);
}

const ISSUED_HEADER = ['codigo', 'participante', 'curso', 'tipo', 'emitido', 'manual', 'estado', 'revocado'];

/**
 * Function: issuedCsv
 *
 * What was issued (the page being viewed) as CSV, with the same rules as the participant list. Dates are the day printed on the certificate, in ISO so
 * they sort; `labels` translates the type and the status and gives the «sí»/«no» of «manual».
 */
export function issuedCsv(rows: IssuedItem[], labels: { type: (t: IssuedItem['type']) => string; status: (s: IssuedItem['status']) => string; yes: string; no: string }): string {
  const lines = rows.map((r) => [
    r.code, r.participantName, r.courseName, labels.type(r.type), r.issuedOn, r.manual ? labels.yes : labels.no, labels.status(r.status), r.revokedOn ?? '',
  ].map(cell).join(';'));
  return `\uFEFF${[ISSUED_HEADER.join(';'), ...lines].join('\r\n')}\r\n`;
}

/**
 * Function: downloadIssuedCsv
 *
 * Downloads the CSV from <issuedCsv> with the given name.
 */
export function downloadIssuedCsv(rows: IssuedItem[], labels: Parameters<typeof issuedCsv>[1], filename: string): void {
  saveBlob(new Blob([issuedCsv(rows, labels)], { type: 'text/csv;charset=utf-8' }), filename);
}
