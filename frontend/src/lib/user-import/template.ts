import { saveBlob } from './api';

/**
 * File: user-import/template.ts
 *
 * Template of the user upload (decision 16 of the plan): it is generated in the browser with the headers in the interface language (the
 * server recognizes them in Spanish or English), separated by «;» and with BOM so that Excel in Spanish opens it in columns and in UTF-8.
 */
const TEMPLATES = {
  es: {
    filename: 'plantilla-usuarios.csv',
    rows: [
      ['correo', 'nombre', 'usuario', 'rol', 'cohorte', 'curso', 'rol_curso', 'paralelo', 'idioma', 'cedula'],
      ['ana.perez@ejemplo.edu', 'Ana Pérez', 'ana.perez', '', '1BGU-A', 'MAT-1', 'student', 'A', 'es', '1712345678'],
    ],
  },
  en: {
    filename: 'users-template.csv',
    rows: [
      ['email', 'name', 'username', 'role', 'cohort', 'course', 'course_role', 'group', 'locale', 'document'],
      ['ana.perez@example.edu', 'Ana Perez', 'ana.perez', '', 'GRADE10-A', 'MATH-1', 'student', 'A', 'en', '1712345678'],
    ],
  },
} as const;

const pick = (locale: string) => (locale === 'en' ? TEMPLATES.en : TEMPLATES.es);

/**
 * Function: templateCsv
 *
 * The template CSV in the given language (`en` or, by default, Spanish), with BOM and separator «;».
 */
export function templateCsv(locale: string): string {
  return `﻿${pick(locale).rows.map((r) => r.join(';')).join('\r\n')}\r\n`;
}

/**
 * Function: downloadTemplate
 *
 * Downloads the <templateCsv> template.
 */
export function downloadTemplate(locale: string): void {
  saveBlob(new Blob([templateCsv(locale)], { type: 'text/csv;charset=utf-8' }), pick(locale).filename);
}
