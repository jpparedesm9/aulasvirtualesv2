import { saveBlob } from './api';

/**
 * File: user-import/template.ts
 *
 * Plantilla de la carga de usuarios (decisión 16 del plan): se genera en el navegador con las cabeceras en el idioma de la interfaz (el
 * servidor las reconoce en español o en inglés), separada por «;» y con BOM para que Excel en español la abra en columnas y en UTF-8.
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
 * El CSV de la plantilla en el idioma dado (`en` o, por defecto, español), con BOM y separador «;».
 */
export function templateCsv(locale: string): string {
  return `﻿${pick(locale).rows.map((r) => r.join(';')).join('\r\n')}\r\n`;
}

/**
 * Function: downloadTemplate
 *
 * Descarga la plantilla de <templateCsv>.
 */
export function downloadTemplate(locale: string): void {
  saveBlob(new Blob([templateCsv(locale)], { type: 'text/csv;charset=utf-8' }), pick(locale).filename);
}
