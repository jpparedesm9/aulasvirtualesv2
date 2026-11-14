/** La pantalla del intento (y su revisión): ruta propia, cargada aparte del aula. */
export const attemptHref = (courseId: string, itemId: string, attemptId: string) =>
  `/courses/${encodeURIComponent(courseId)}/quizzes/${encodeURIComponent(itemId)}/attempt/${encodeURIComponent(attemptId)}`;
