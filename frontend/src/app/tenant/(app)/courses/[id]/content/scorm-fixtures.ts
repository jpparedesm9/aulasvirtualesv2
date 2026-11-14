import type { MaterialItemDto } from '@/lib/api/types';
import type { PersonRow, ScormActivity, ScormMe, ScormPackage, TocNode } from '@/lib/scorm/types';

/** Datos de las pruebas de la actividad SCORM (solo pruebas). El `fetch` simulado es el del banco: `../questions/fixtures`. */

export const scormItem: MaterialItemDto = {
  id: 's9', sectionId: 's1', kind: 'SCORM', block: 'RESOURCES', title: 'Seguridad laboral', position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true,
  file: null, link: null, video: null,
};

export const tocNode = (over: Partial<TocNode> = {}): TocNode => ({ id: 'n1', parentId: null, title: 'Introducción', kind: 'SCO', position: 0, ...over });

export const scormPackage = (over: Partial<ScormPackage> = {}): ScormPackage => ({
  id: 'p1', status: 'READY', failureReason: null, version: '1.2', title: 'Seguridad', unzippedBytes: 5_000_000, fileCount: 42, createdAt: '2030-05-01T10:00:00Z', readyAt: '2030-05-01T10:01:00Z',
  toc: [tocNode(), tocNode({ id: 'n2', parentId: 'n1', title: 'Lección 1', position: 1 })], ...over,
});

export const activity = (over: Partial<ScormActivity> = {}): ScormActivity => ({
  itemId: 's9', sectionId: 's1', title: 'Seguridad laboral', status: 'PUBLISHED', available: true,
  settings: { openAt: null, closeAt: null, maxAttempts: 1, scoreMethod: 'AVERAGE', attemptMethod: 'HIGHEST', maxPoints: 10, completion: 'ALL_SCOS' },
  current: scormPackage(), replacement: null, attemptsCount: 0, canEdit: true, canGrade: true, readOnly: false, ...over,
});

export const me = (over: Partial<ScormMe> = {}): ScormMe => ({
  available: true, window: 'OPEN', opensAt: null, closesAt: null, attemptsAllowed: 1, attemptsUsed: 0, canStartNew: true, inProgress: false, maxPoints: 10, packageStatus: 'READY', attempts: [], ...over,
});

export const person = (over: Partial<PersonRow> = {}): PersonRow => ({
  userId: 'u1', name: 'Ana Pérez', email: 'ana@x.test', groups: ['Paralelo A'], state: 'FINISHED', attempts: 1, grade: 8.5, totalSeconds: 1500, lastActivityAt: '2030-05-10T15:30:00Z', ...over,
});
