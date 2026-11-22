/**
 * Type: BadgeCode
 *
 * Catálogo de insignias (mismo orden y códigos que el backend, `BadgeService`).
 */
export type BadgeCode = 'FIRST_PARTICIPATION' | 'ON_TIME_5' | 'ACCEPTED_ANSWER';

export interface BadgeProgress { current: number; target: number }

/**
 * Interface: BadgeDto
 *
 * Una insignia del catálogo para quien consulta; `awardedAt` solo si está ganada y `progress` solo en `ON_TIME_5`.
 */
export interface BadgeDto { code: BadgeCode; earned: boolean; awardedAt: string | null; progress: BadgeProgress | null }

export interface MyBadges { items: BadgeDto[] }

/**
 * Interface: StudentBadges
 *
 * Insignias de un estudiante del curso; `badges` son códigos (pueden venir códigos que este cliente aún no conoce).
 */
export interface StudentBadges { userId: string; badges: string[] }

export interface CourseBadges { items: StudentBadges[] }
