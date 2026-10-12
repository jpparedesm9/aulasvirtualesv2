/** Raíz de las claves de gamificación (cuelga de ella cualquier consulta futura). */
export const gamificationKey = ['gamification'] as const;
export const myBadgesKey = [...gamificationKey, 'me', 'badges'] as const;
