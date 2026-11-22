import { saveBlob } from '@/lib/user-import/api';
import type { EnrolmentStatus, IssuedItem, ParticipantRow } from './types';

/**
 * File: certificates/csv.ts
 *
 * Exportación a CSV, generada en el navegador, de la lista de participantes y de los certificados emitidos. Separador «;» y BOM para que
 * Excel en español abra las columnas en UTF-8.
 */
const HEADER = ['nombre', 'usuario', 'paralelo', 'matricula', 'obligatorios', 'asistencia', 'nota', 'visto_bueno', 'participacion', 'aprobacion'];

/**
 * Function: cell
 *
 * Una celda: se neutraliza lo que una hoja de cálculo ejecutaría como fórmula y se entrecomilla lo que lleve «;», comillas o saltos de línea.
 */
function cell(value: string): string {
  const safe = /^[=+\-@\t\r]/.test(value) ? `'${value}` : value;
  return /[;"\r\n]/.test(safe) ? `"${safe.replaceAll('"', '""')}"` : safe;
}

/**
 * Function: participantsCsv
 *
 * Lista de participantes como CSV (se genera en el navegador, como la plantilla de usuarios): separada por «;» y con BOM para que Excel en español
 * la abra en columnas y en UTF-8. `enrolment` traduce el estado de la matrícula; participación y aprobación van con el código del estado.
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
 * Descarga el CSV de <participantsCsv> con el nombre dado.
 */
export function downloadParticipantsCsv(rows: ParticipantRow[], enrolment: (status: EnrolmentStatus) => string, filename: string): void {
  saveBlob(new Blob([participantsCsv(rows, enrolment)], { type: 'text/csv;charset=utf-8' }), filename);
}

const ISSUED_HEADER = ['codigo', 'participante', 'curso', 'tipo', 'emitido', 'manual', 'estado', 'revocado'];

/**
 * Function: issuedCsv
 *
 * Lo emitido (la página que se está viendo) como CSV, con las mismas reglas que la lista de participantes. Las fechas son el día impreso en el certificado, en ISO para
 * que sean ordenables; `labels` traduce el tipo y el estado y da el «sí»/«no» de «manual».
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
 * Descarga el CSV de <issuedCsv> con el nombre dado.
 */
export function downloadIssuedCsv(rows: IssuedItem[], labels: Parameters<typeof issuedCsv>[1], filename: string): void {
  saveBlob(new Blob([issuedCsv(rows, labels)], { type: 'text/csv;charset=utf-8' }), filename);
}
