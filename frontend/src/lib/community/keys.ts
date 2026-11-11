// Claves de caché compartidas por los hooks del foro; viven aparte para que `activity.ts` (ruta del material) no arrastre todos los hooks.

/**
 * Raíz de las claves de un espacio: el muro conserva `['forum', courseId, …]`; una actividad cuelga de `['forum', courseId, 'in', spaceId, …]`.
 * Así invalidar el muro (`['forum', courseId, 'topics']`) no toca las consultas de ninguna actividad ni al revés.
 */
export const scopeKey = (courseId: string, spaceId?: string) => (spaceId ? (['forum', courseId, 'in', spaceId] as const) : (['forum', courseId] as const));

/** Raíz de las consultas de actividad de un curso: la participación (`myTopics`/`myReplies`) se refresca al publicar o borrar. */
export const activityRootKey = (courseId: string) => ['forum', courseId, 'activity'] as const;

export const spaceKey = (courseId: string, spaceId?: string) => [...scopeKey(courseId, spaceId), 'space'] as const;

/** Informe de participación de una actividad: cuelga de la raíz de actividad para refrescarse junto con `myTopics`/`myReplies` y las respuestas aceptadas. */
export const participationKey = (courseId: string, spaceId: string, group: string | null = null) => [...activityRootKey(courseId), 'participation', spaceId, group ?? 'ALL'] as const;

/** Búsqueda por significado: cuelga de `search` pero con un segmento propio, así que no choca con la de palabras (`[…, 'search', q]`). */
export const semanticSearchKey = (courseId: string, q: string, spaceId?: string) => [...scopeKey(courseId, spaceId), 'search', 'semantic', q] as const;
