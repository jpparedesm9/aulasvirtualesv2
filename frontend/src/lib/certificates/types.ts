import type { GroupRef } from '@/lib/api/types';

export type { GroupRef };

/** Estado de un participante frente a un tipo de certificado (`Outcome` del servidor). */
export type Outcome = 'NOT_ENABLED' | 'IN_PROGRESS' | 'AWAITING_GRADING' | 'AWAITING_ENDORSEMENT' | 'NOT_REACHED' | 'QUALIFIED';

/** `requiredItems`/`requiredAssignments`: obligatorios vivos ahora; `minAttendancePercent` nulo = sin mínimo. */
export interface CertificateSettings {
  participation: boolean; approval: boolean; minAttendancePercent: number | null; minGradePercent: number; requireEndorsement: boolean;
  requiredItems: number; requiredAssignments: number; canConfigure: boolean;
}
export type SettingsInput = Pick<CertificateSettings, 'participation' | 'approval' | 'minAttendancePercent' | 'minGradePercent' | 'requireEndorsement'>;

export interface AttendanceSummary { held: number; attended: number; percent: number | null }
export interface GradeSummary { percent: number | null; ungraded: number; awaitingSubmission: number }
export type EnrolmentStatus = 'ACTIVE' | 'SUSPENDED' | 'EXPIRED';
export interface ParticipantRow {
  userId: string; displayName: string; username: string; groups: GroupRef[]; enrolmentStatus: EnrolmentStatus;
  requiredDone: number; requiredTotal: number; attendance: AttendanceSummary; grade: GradeSummary | null;
  endorsed: boolean; endorsedBy: string | null; endorsedAt: string | null; participation: Outcome; approval: Outcome;
}
/** `restricted`: quien mira solo ve a los estudiantes de sus paralelos. */
export interface ParticipantsView { restricted: boolean; rows: ParticipantRow[] }

/** Valores de `state` de la lista; `all` = sin filtro. */
export type StateFilter = 'all' | 'qualified' | 'awaiting-endorsement' | 'awaiting-grading' | 'in-progress' | 'not-reached';
export interface ParticipantsFilter { group: string | null; state: StateFilter }

export interface PendingItem { itemId: string; title: string }
export interface MyCertificateStatus {
  enabled: true; participation: Outcome; approval: Outcome; requiredDone: number; requiredTotal: number; pending: PendingItem[];
  attendance: { held: number; attended: number; percent: number | null; minPercent: number | null };
  grade: { percent: number | null; minPercent: number; ungraded: number; awaitingSubmission: number } | null;
  requireEndorsement: boolean; endorsed: boolean;
}
export type MyCertificate = { enabled: false } | MyCertificateStatus;
