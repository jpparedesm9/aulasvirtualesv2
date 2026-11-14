import type { LaunchView } from '@/lib/scorm/types';

/** Datos de las pruebas del reproductor (solo pruebas). El `fetch` simulado es el del banco: `../../questions/fixtures`. */

export const CONTENT_ORIGIN = 'https://contenido.test';
export const PLAYER_URL = `${CONTENT_ORIGIN}/player/v1.token`;
export const BASE = '/bff/tenant/courses/c1/scorm/i1';
export const commitUrl = (scoId: string, attemptId = 'a1') => `${BASE}/attempts/${attemptId}/scos/${scoId}`;

/** Un paquete 1.2 con una carpeta, dos módulos con seguimiento y un recurso sin seguimiento. */
export const launchView = (over: Partial<LaunchView> = {}): LaunchView => ({
  mode: 'NORMAL', attemptId: 'a1', attemptNumber: 1, version: '1.2', playerUrl: PLAYER_URL, contentOrigin: CONTENT_ORIGIN,
  expiresAt: '2099-01-01T00:00:00Z', startScoId: 'n1',
  toc: [
    { id: 'f1', parentId: null, title: 'Unidad 1', kind: 'FOLDER', position: 0 },
    { id: 'n1', parentId: 'f1', title: 'Introducción', kind: 'SCO', position: 1, launchPath: 'intro/index.html' },
    { id: 'n2', parentId: 'f1', title: 'Evaluación', kind: 'SCO', position: 2, launchPath: 'quiz/index.html?modo=final' },
    { id: 'g1', parentId: null, title: 'Glosario', kind: 'ASSET', position: 3, launchPath: 'glosario.html' },
  ],
  scos: {
    n1: { seq: 3, status: 'IN_PROGRESS', cmi: { 'cmi.core.student_id': 'u1', 'cmi.core.entry': 'resume', 'cmi.core.lesson_location': 'p2', 'cmi.core.lesson_status': 'incomplete' } },
    n2: { seq: 0, status: 'NOT_STARTED', cmi: { 'cmi.core.student_id': 'u1', 'cmi.core.entry': 'ab-initio' } },
  },
  ...over,
});

/** Un paquete de un solo módulo. */
export const singleScoLaunch = (over: Partial<LaunchView> = {}): LaunchView => launchView({
  toc: [{ id: 'n1', parentId: null, title: 'Curso completo', kind: 'SCO', position: 0, launchPath: 'index.html' }],
  scos: { n1: { seq: 0, status: 'NOT_STARTED', cmi: { 'cmi.core.entry': 'ab-initio' } } },
  ...over,
});
