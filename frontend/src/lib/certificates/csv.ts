import { saveBlob } from '@/lib/user-import/api';
import type { EnrolmentStatus, ParticipantRow } from './types';

const HEADER = ['nombre', 'usuario', 'paralelo', 'matricula', 'obligatorios', 'asistencia', 'nota', 'visto_bueno', 'participacion', 'aprobacion'];

/** Una celda: se neutraliza lo que una hoja de cálculo ejecutaría como fórmula y se entrecomilla lo que lleve «;», comillas o saltos de línea. */
function cell(value: string): string {
  const safe = /^[=+\-@\t\r]/.test(value) ? `'${value}` : value;
  return /[;"\r\n]/.test(safe) ? `"${safe.replaceAll('"', '""')}"` : safe;
}

/**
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

export function downloadParticipantsCsv(rows: ParticipantRow[], enrolment: (status: EnrolmentStatus) => string, filename: string): void {
  saveBlob(new Blob([participantsCsv(rows, enrolment)], { type: 'text/csv;charset=utf-8' }), filename);
}
