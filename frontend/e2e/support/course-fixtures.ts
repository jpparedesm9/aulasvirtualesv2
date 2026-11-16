import { join } from 'node:path';
import { expect, type Browser, type Page } from '@playwright/test';
import type { Tenant } from '../fixtures';
import { call, createUser, loginAs } from './site-helpers';
import { zipFolder } from './zip';

/** Un curso publicado con una unidad, un enlace, un vídeo de YouTube y una tarea con una entrega, listo para recorrer sus pantallas. */
export interface CourseFixture {
  courseId: string;
  sectionId: string;
  linkId: string;
  videoId: string;
  assignmentId: string;
  /** Alumna matriculada que entregó la tarea (contraseña `USER_PASSWORD` de site-helpers). */
  studentUsername: string;
  /** Profesor del curso (rol `teacher`), para recorrer lo que cambia en su vista. */
  teacherUsername: string;
}

export const YOUTUBE_ID = 'dQw4w9WgXcQ';

/**
 * Crea el curso con los mismos endpoints del BFF que usan courses-flows/material-flows (sin tocar almacenamiento: nada de archivos).
 * Debe llamarse con una página ya autenticada como administrador de la institución. Una alumna entrega la tarea para que el panel de entregas tenga una fila.
 */
export async function buildCourseFixture(page: Page, browser: Browser, t: Tenant, shortName: string): Promise<CourseFixture> {
  await page.goto(`http://${t.host}/courses`);
  const course = await call<{ id: string }>(page, 'POST', 'tenant/courses', { shortName, fullName: `Curso ${shortName} con un nombre bastante largo para probar el ajuste` });
  const section = await call<{ id: string }>(page, 'POST', `tenant/courses/${course.id}/sections`, { title: 'Unidad 1 con un título largo para probar el ajuste de línea' });
  const link = await call<{ id: string }>(page, 'POST', `tenant/sections/${section.id}/items`, { kind: 'LINK', url: 'https://example.org/una/ruta/muy/larga/que/no/debe/desbordar/la/pantalla', title: 'Lectura' });
  const video = await call<{ id: string }>(page, 'POST', `tenant/sections/${section.id}/items`, { kind: 'VIDEO', url: `https://youtu.be/${YOUTUBE_ID}`, title: 'Clase grabada' });
  const assignment = await call<{ itemId: string }>(page, 'POST', `tenant/courses/${course.id}/assignments/sections/${section.id}`, {
    title: 'Ensayo final', instructions: 'Escribe un ensayo sobre la unidad.', acceptFiles: false, acceptText: true, acceptLink: true, maxPoints: 10,
  });
  await call(page, 'PUT', `tenant/sections/${section.id}/publication`, { status: 'PUBLISHED' });
  for (const id of [link.id, video.id, assignment.itemId]) await call(page, 'PUT', `tenant/items/${id}/publication`, { status: 'PUBLISHED' });

  const username = `alu-${shortName.toLowerCase()}`;
  const studentId = await createUser(page, t, username);
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [studentId], roleCode: 'student' });
  const teacherUsername = `prof-${shortName.toLowerCase()}`;
  const teacherId = await createUser(page, t, teacherUsername);
  await call(page, 'POST', `tenant/courses/${course.id}/enrollments`, { userIds: [teacherId], roleCode: 'teacher' });
  const ctx = await browser.newContext();
  try {
    const student = await ctx.newPage();
    await loginAs(student, t, username);
    await student.waitForURL(`http://${t.host}/`);
    await call(student, 'PUT', `tenant/courses/${course.id}/assignments/${assignment.itemId}/submission`, { text: 'Mi ensayo sobre la unidad, con un texto de ejemplo.', linkUrl: null, assetIds: [] });
  } finally {
    await ctx.close();
  }
  return { courseId: course.id, sectionId: section.id, linkId: link.id, videoId: video.id, assignmentId: assignment.itemId, studentUsername: username, teacherUsername };
}


/** El curso del fixture repartido en dos paralelos, con una persona de cada rol docente asignada al A y una alumna entregada en cada paralelo. */
export interface SectionsFixture extends CourseFixture {
  groupAId: string;
  groupBId: string;
  groupAName: string;
  groupBName: string;
  /** Docente sin edición (rol `assistant`, puede calificar) asignada al paralelo A. */
  assistantUsername: string;
  /** Docente con edición asignada al paralelo A. */
  editingTeacherUsername: string;
  /** Alumna del paralelo B, con una entrega hecha. La del paralelo A es `studentUsername`. */
  studentBUsername: string;
  studentBId: string;
  studentAId: string;
}

/** Una entrega de texto hecha por la propia alumna (otro contexto: la página del administrador conserva su sesión). */
export async function submitAs(browser: Browser, t: Tenant, username: string, courseId: string, assignmentId: string): Promise<void> {
  const ctx = await browser.newContext();
  try {
    const student = await ctx.newPage();
    await loginAs(student, t, username);
    await student.waitForURL(`http://${t.host}/`);
    await call(student, 'PUT', `tenant/courses/${courseId}/assignments/${assignmentId}/submission`, { text: `Entrega de ${username}.`, linkUrl: null, assetIds: [] });
  } finally {
    await ctx.close();
  }
}

/**
 * Reparte un curso ya construido en dos paralelos (A y B) por la API, sin cambiar el modo (queda en «No separar»).
 * Va aparte de `buildCourseFixture` para no tocar a quienes ya lo llaman. Página autenticada como administrador.
 */
export async function addSections(page: Page, browser: Browser, t: Tenant, base: CourseFixture, tag: string): Promise<SectionsFixture> {
  const id = base.courseId;
  const groupAName = `Paralelo A ${tag}`;
  const groupBName = `Paralelo B ${tag}`;
  const a = await call<{ id: string }>(page, 'POST', `tenant/courses/${id}/groups`, { name: groupAName });
  const b = await call<{ id: string }>(page, 'POST', `tenant/courses/${id}/groups`, { name: groupBName });
  const t0 = tag.toLowerCase();
  const assistantUsername = `asis-${t0}`;
  const editingTeacherUsername = `edit-${t0}`;
  const studentBUsername = `alub-${t0}`;
  const assistantId = await createUser(page, t, assistantUsername);
  const editingId = await createUser(page, t, editingTeacherUsername);
  const studentBId = await createUser(page, t, studentBUsername);
  await call(page, 'POST', `tenant/courses/${id}/enrollments`, { userIds: [assistantId], roleCode: 'assistant' });
  await call(page, 'POST', `tenant/courses/${id}/enrollments`, { userIds: [editingId], roleCode: 'teacher' });
  await call(page, 'POST', `tenant/courses/${id}/enrollments`, { userIds: [studentBId], roleCode: 'student' });
  const me = await call<{ content: { user: { id: string; username?: string; email: string } }[] }>(page, 'GET', `tenant/courses/${id}/participants?size=50&query=${encodeURIComponent(base.studentUsername)}`);
  const studentAId = me.content[0]!.user.id;
  await call(page, 'POST', `tenant/courses/${id}/groups/${a.id}/members`, { userIds: [studentAId, assistantId, editingId] });
  await call(page, 'POST', `tenant/courses/${id}/groups/${b.id}/members`, { userIds: [studentBId] });
  await submitAs(browser, t, studentBUsername, id, base.assignmentId);
  return { ...base, groupAId: a.id, groupBId: b.id, groupAName, groupBName, assistantUsername, editingTeacherUsername, studentBUsername, studentBId, studentAId };
}

export type PeriodStatus = 'PLANNED' | 'ACTIVE' | 'CLOSED';

/** Crea un periodo académico (nace planificado) y devuelve su id. Página autenticada con `period:manage` (el administrador). */
export async function createPeriod(page: Page, name: string): Promise<string> {
  return (await call<{ id: string }>(page, 'POST', 'tenant/periods', { name })).id;
}

/** Asigna el periodo al curso por el PATCH de Ajustes (el periodo no puede estar cerrado: 409 `PERIOD_CLOSED`). */
export async function assignPeriod(page: Page, courseId: string, periodId: string): Promise<void> {
  await call(page, 'PATCH', `tenant/courses/${courseId}`, { periodId });
}

/** Cambia el estado del periodo: `CLOSED` deja sus cursos en solo lectura y `ACTIVE` los reabre. */
export async function setPeriodStatus(page: Page, periodId: string, status: PeriodStatus): Promise<void> {
  await call(page, 'PUT', `tenant/periods/${periodId}/status`, { status });
}

/** Una casilla de la estructura de un cuestionario: fija (`questionId`) o al azar de una categoría (`randomCategoryId`). Páginas desde 1. */
export interface QuizSlot { questionId?: string; randomCategoryId?: string; points: number; page: number }

/** Lo que `createQuiz` deja armado: la configuración (`PATCH`, campos de `QuizPatch`), la estructura y, si se pide, publicado. */
export interface QuizSetup {
  title: string;
  /** Apartado de la unidad; sin él, «Evaluación» (`ASSESSMENT`). */
  block?: 'RESOURCES' | 'ACTIVITIES' | 'ASSESSMENT' | 'PROJECT' | 'LIVE';
  settings?: Record<string, unknown>;
  slots?: QuizSlot[];
  publish?: boolean;
}

/**
 * Crea un cuestionario por la API (nace en borrador), con su configuración y su estructura, y lo publica si se pide. Devuelve el id del
 * ítem. Página autenticada con `course:update` en el curso (el administrador o un docente con edición); la unidad ya debe existir.
 */
export async function createQuiz(page: Page, courseId: string, sectionId: string, setup: QuizSetup): Promise<string> {
  const { itemId } = await call<{ itemId: string }>(page, 'POST', `tenant/courses/${courseId}/quizzes/sections/${sectionId}`, { title: setup.title, ...(setup.block ? { block: setup.block } : {}) });
  if (setup.settings) await call(page, 'PATCH', `tenant/courses/${courseId}/quizzes/${itemId}`, setup.settings);
  if (setup.slots) await call(page, 'PUT', `tenant/courses/${courseId}/quizzes/${itemId}/structure`, setup.slots);
  if (setup.publish) await call(page, 'PUT', `tenant/items/${itemId}/publication`, { status: 'PUBLISHED' });
  return itemId;
}

/** Lo opcional de `createScorm`: el título (si no, el nombre de la carpeta), la configuración (`PATCH`, campos de `ScormPatch`) y publicar. */
export interface ScormSetup { title?: string; block?: 'RESOURCES' | 'ACTIVITIES' | 'ASSESSMENT' | 'PROJECT' | 'LIVE'; settings?: Record<string, unknown>; publish?: boolean }

/**
 * Crea una actividad SCORM por la API con el paquete de `e2e/fixtures/scorm/<folder>` (comprimido al vuelo con `zipFolder`), sube el
 * `.zip` al almacén con el ticket (desde Node: sin CORS) y espera a que el paquete quede `READY`; si se pide, la configura y la publica.
 * Devuelve el id del ítem. Necesita almacén (`hasStorage`) y el contenido SCORM configurado en el backend. Página autenticada con
 * `course:update` en el curso; la unidad ya debe existir.
 */
export async function createScorm(page: Page, courseId: string, sectionId: string, folder: string, setup: ScormSetup = {}): Promise<string> {
  const base = `tenant/courses/${courseId}/scorm`;
  const { itemId } = await call<{ itemId: string }>(page, 'POST', `${base}/sections/${sectionId}`, { title: setup.title ?? folder, ...(setup.block ? { block: setup.block } : {}) });
  const zip = zipFolder(join(__dirname, '..', 'fixtures', 'scorm', folder));
  const ticket = await call<{ assetId: string; uploadUrl: string; headers: Record<string, string> }>(page, 'POST', `${base}/${itemId}/package/upload`, {
    filename: `${folder}.zip`, contentType: 'application/zip', sizeBytes: zip.length,
  });
  const put = await page.request.put(ticket.uploadUrl, { headers: ticket.headers, data: zip });
  if (!put.ok()) throw new Error(`PUT del paquete → ${put.status()} ${await put.text()}`);
  await call(page, 'POST', `${base}/${itemId}/package/${ticket.assetId}/complete`);
  // El trabajo de fondo procesa cada 5 s, de uno en uno por réplica. Un fallo se informa con su motivo (no hace falta esperar al plazo).
  await expect.poll(async () => {
    const { current } = await call<{ current: { status: string; failureReason: string | null } | null }>(page, 'GET', `${base}/${itemId}`);
    return current?.status === 'FAILED' ? `FAILED (${current.failureReason})` : current?.status;
  }, { timeout: 60_000, intervals: [500, 1_000, 2_000] }).toMatch(/^(READY|FAILED)/);
  const { current } = await call<{ current: { status: string; failureReason: string | null } | null }>(page, 'GET', `${base}/${itemId}`);
  expect(current?.status, `paquete ${folder}: ${current?.failureReason ?? ''}`).toBe('READY');
  if (setup.settings) await call(page, 'PATCH', `${base}/${itemId}`, setup.settings);
  if (setup.publish) await call(page, 'PUT', `tenant/items/${itemId}/publication`, { status: 'PUBLISHED' });
  return itemId;
}

/** Una pregunta del banco del curso, por la API, en la categoría por omisión («General», que nace con la primera lectura del banco: créalas una tras otra). */
export async function createQuestion(page: Page, courseId: string, type: string, name: string, data: unknown): Promise<string> {
  await call(page, 'GET', `tenant/courses/${courseId}/question-bank/categories`);
  const q = await call<{ id: string }>(page, 'POST', `tenant/courses/${courseId}/question-bank/questions`, {
    type, categoryId: null, name, textMd: `${name}: un enunciado con **negrita** y bastante texto para que tenga que ajustarse en pantallas estrechas.`,
    images: [], defaultPoints: null, generalFeedbackMd: null, data,
  });
  return q.id;
}
