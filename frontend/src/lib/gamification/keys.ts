/** Raíz de las claves de gamificación (cuelga de ella cualquier consulta futura). */
export const gamificationKey = ['gamification'] as const;
export const myBadgesKey = [...gamificationKey, 'me', 'badges'] as const;
/** Insignias de todos los estudiantes de un curso (una sola respuesta, no por página del informe). */
export const courseBadgesKey = (courseId: string) => [...gamificationKey, 'course', courseId, 'students'] as const;
