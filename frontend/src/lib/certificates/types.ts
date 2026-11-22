/**
 * File: certificates/types.ts
 *
 * Certificate contracts: per-course settings, participants, templates, issued certificates and public verification.
 */
import type { GroupRef } from '@/lib/api/types';

export type { GroupRef };

/**
 * Type: Outcome
 *
 * Status of a participant with respect to a certificate type (the server's `Outcome`).
 */
export type Outcome = 'NOT_ENABLED' | 'IN_PROGRESS' | 'AWAITING_GRADING' | 'AWAITING_ENDORSEMENT' | 'NOT_REACHED' | 'QUALIFIED';

/**
 * Interface: CertificateSettings
 *
 * `requiredItems`/`requiredAssignments`: required items live now; `minAttendancePercent` null = no minimum; `gradedItems`: the gradebook
 * has something that counts toward the grade (without that, approval cannot be enabled).
 */
export interface CertificateSettings {
  participation: boolean; approval: boolean; minAttendancePercent: number | null; minGradePercent: number; requireEndorsement: boolean;
  requiredItems: number; requiredAssignments: number; canConfigure: boolean; gradedItems: boolean;
  /** Template chosen for the course; null = the institution's default. */
  templateId: string | null;
}
/**
 * Type: SettingsInput
 *
 * Everything is always sent: a `PUT` without `templateId` resets the default template.
 */
export type SettingsInput = Pick<CertificateSettings, 'participation' | 'approval' | 'minAttendancePercent' | 'minGradePercent' | 'requireEndorsement' | 'templateId'>;

/**
 * Interface: IssuedRef
 *
 * An issued certificate as seen by the list and «Tu certificado»: the current one or, if there is none, the last revoked one.
 */
export interface IssuedRef { id: string; code: string; status: 'VALID' | 'REVOKED'; issuedAt: string }

export interface AttendanceSummary { held: number; attended: number; percent: number | null }
export interface GradeSummary { percent: number | null; ungraded: number; awaitingSubmission: number }
export type EnrolmentStatus = 'ACTIVE' | 'SUSPENDED' | 'EXPIRED';
export interface ParticipantRow {
  userId: string; displayName: string; username: string; groups: GroupRef[]; enrolmentStatus: EnrolmentStatus;
  requiredDone: number; requiredTotal: number; attendance: AttendanceSummary; grade: GradeSummary | null;
  endorsed: boolean; endorsedBy: string | null; endorsedAt: string | null; participation: Outcome; approval: Outcome;
  participationCertificate: IssuedRef | null; approvalCertificate: IssuedRef | null;
}
/**
 * Interface: ParticipantsView
 *
 * `restricted`: the viewer only sees the students of their own groups (paralelos).
 */
export interface ParticipantsView { restricted: boolean; rows: ParticipantRow[] }

/**
 * Type: StateFilter
 *
 * `state` values of the list; `all` = no filter.
 */
export type StateFilter = 'all' | 'qualified' | 'awaiting-endorsement' | 'awaiting-grading' | 'in-progress' | 'not-reached';
export interface ParticipantsFilter { group: string | null; state: StateFilter }

export interface PendingItem { itemId: string; title: string }
export interface MyCertificateStatus {
  enabled: true; participation: Outcome; approval: Outcome; requiredDone: number; requiredTotal: number; pending: PendingItem[];
  attendance: { held: number; attended: number; percent: number | null; minPercent: number | null };
  grade: { percent: number | null; minPercent: number; ungraded: number; awaitingSubmission: number } | null;
  requireEndorsement: boolean; endorsed: boolean;
  participationCertificate: IssuedRef | null; approvalCertificate: IssuedRef | null;
}
export type MyCertificate = { enabled: false } | MyCertificateStatus;

/**
 * Type: TemplateStyle
 *
 * Institution administration (`certificate:manage`): templates and list of what was issued. Visual style of a template.
 */
export type TemplateStyle = 'CLASSIC' | 'MODERN' | 'SOBER' | 'BAND';
export const TEMPLATE_STYLES: readonly TemplateStyle[] = ['CLASSIC', 'MODERN', 'SOBER', 'BAND'];
/**
 * Constant: MAX_SIGNATURES
 *
 * Cap of signatures per template (the server rejects more).
 */
export const MAX_SIGNATURES = 3;
export type CertificateKind = 'PARTICIPATION' | 'APPROVAL';

export interface TemplateSignatureView { assetId: string | null; url: string | null; name: string; role: string }
/**
 * Interface: TemplateView
 *
 * `usedBy`: courses that use it (those that chose it and, if it is the default, the active ones without a choice).
 */
export interface TemplateView {
  id: string; name: string; style: TemplateStyle; accentColor: string; logoAssetId: string | null; logoUrl: string | null;
  signatures: TemplateSignatureView[]; showHours: boolean; showDates: boolean; showGrade: boolean; showPeriod: boolean; showNationalId: boolean;
  footerText: string | null; isDefault: boolean; usedBy: number;
}
export interface TemplateSignatureInput { assetId: string | null; name: string; role: string }
/**
 * Interface: TemplateInput
 *
 * Everything is always sent: an absent field is reset on the server.
 */
export interface TemplateInput {
  name: string; style: TemplateStyle; accentColor: string; logoAssetId: string | null; signatures: TemplateSignatureInput[];
  showHours: boolean; showDates: boolean; showGrade: boolean; showPeriod: boolean; showNationalId: boolean; footerText: string | null; isDefault: boolean;
}

export type IssuedStatus = 'VALID' | 'REVOKED';
export interface IssuedItem {
  id: string; code: string; type: CertificateKind; status: IssuedStatus; participantName: string; courseName: string;
  issuedAt: string; issuedOn: string; manual: boolean; revokedAt: string | null; revokedOn: string | null;
}
export interface IssuedPage { items: IssuedItem[]; total: number }
/**
 * Interface: IssuedFilter
 *
 * `from`/`to`: inclusive `yyyy-MM-dd` days; `page` from 0. Empty = no filter.
 */
export interface IssuedFilter { q: string; status: '' | IssuedStatus; from: string; to: string; page: number }
export const ISSUED_PAGE_SIZE = 25;

/**
 * Type: OrderKind
 *
 * What the server admits when issuing by hand (`type`) and in bulk orders.
 */
export type OrderKind = 'ISSUE_QUALIFIED' | 'REGENERATE';
/**
 * Constant: ORDER_BATCH
 *
 * The server admits up to 500 people per order.
 */
export const ORDER_BATCH = 500;
export interface OrderProgress { status: 'PENDING' | 'RUNNING' | 'DONE'; done: number; failed: number; total: number }

/**
 * Interface: MyIssuedCertificate
 *
 * A row of «Mis certificados» (`/api/tenant/me/certificates`): from the snapshot; `hours` null if the template did not print it; `verificationUrl` absolute.
 */
export interface MyIssuedCertificate {
  id: string; code: string; type: CertificateKind; status: IssuedStatus; courseName: string; hours: number | null; issuedAt: string; issuedOn: string; verificationUrl: string;
}

/**
 * Interface: PublicVerification
 *
 * `issuedOn`/`revokedOn` dates: the day printed on the PDF (platform zone, `yyyy-MM-dd`); this is what is shown, never the converted
 * instant. What the person verifying a code sees (`/api/public/certificates/{code}`); `yyyy-MM-dd` dates (period) or instant (issue, revocation). */
export interface PublicVerification {
  status: IssuedStatus; type: CertificateKind; participantName: string; nationalIdMasked: string | null; courseName: string; hours: number | null;
  start: string | null; end: string | null; issuedAt: string; issuedOn: string; revokedAt: string | null; revokedOn: string | null; code: string; institution: { name: string; logoUrl: string | null };
}
