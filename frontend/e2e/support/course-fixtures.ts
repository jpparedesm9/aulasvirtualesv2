import type { Browser, Page } from '@playwright/test';
import type { Tenant } from '../fixtures';
import { call, createUser, loginAs } from './site-helpers';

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

