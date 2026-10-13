/** Cuelga de la raíz del foro del curso, pero fuera de `topics`/`in`: invalidar el muro o un espacio no la toca. */
export const videoSpaceKey = (courseId: string, itemId: string) => ['forum', courseId, 'video', itemId] as const;
