/**
 * File: progress/types.ts
 *
 * Contract of a course's progress (`tenant/courses/{id}/progress`).
 */

/**
 * Interface: Beat
 *
 * Playback heartbeat: seconds watched since the previous one, current position and, if known, duration.
 */
export interface Beat { deltaSeconds: number; position: number; duration?: number }
export interface ItemProgress { itemId: string; completed: boolean; position: number }
export interface Counts { done: number; total: number; percent: number }
/**
 * Interface: CourseProgress
 *
 * Progress in a course: course totals, per section and per item. `tracked=false` means no progress is recorded for this person.
 */
export interface CourseProgress { tracked: boolean; course: Counts; sections: Array<{ sectionId: string; counts: Counts }>; items: ItemProgress[] }
export interface ParticipantProgress { userId: string; done: number; total: number; percent: number }
