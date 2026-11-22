/**
 * Type: BadgeCode
 *
 * Badge catalog (same order and codes as the backend, `BadgeService`).
 */
export type BadgeCode = 'FIRST_PARTICIPATION' | 'ON_TIME_5' | 'ACCEPTED_ANSWER';

export interface BadgeProgress { current: number; target: number }

/**
 * Interface: BadgeDto
 *
 * A catalog badge for the person querying; `awardedAt` only if earned and `progress` only on `ON_TIME_5`.
 */
export interface BadgeDto { code: BadgeCode; earned: boolean; awardedAt: string | null; progress: BadgeProgress | null }

export interface MyBadges { items: BadgeDto[] }

/**
 * Interface: StudentBadges
 *
 * Badges of a course student; `badges` are codes (codes this client does not know yet may arrive).
 */
export interface StudentBadges { userId: string; badges: string[] }

export interface CourseBadges { items: StudentBadges[] }
