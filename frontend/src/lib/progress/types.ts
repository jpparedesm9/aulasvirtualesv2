/**
 * File: progress/types.ts
 *
 * Contrato del progreso de un curso (`tenant/courses/{id}/progress`).
 */

/**
 * Interface: Beat
 *
 * Latido de reproducción: segundos vistos desde el anterior, posición actual y, si se conoce, duración.
 */
export interface Beat { deltaSeconds: number; position: number; duration?: number }
export interface ItemProgress { itemId: string; completed: boolean; position: number }
export interface Counts { done: number; total: number; percent: number }
/**
 * Interface: CourseProgress
 *
 * Progreso en un curso: totales del curso, por sección y por ítem. `tracked=false` significa que no se registra progreso para esta persona.
 */
export interface CourseProgress { tracked: boolean; course: Counts; sections: Array<{ sectionId: string; counts: Counts }>; items: ItemProgress[] }
export interface ParticipantProgress { userId: string; done: number; total: number; percent: number }
