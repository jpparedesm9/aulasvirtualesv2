/**
 * File: certificates/types.ts
 *
 * Contratos de los certificados: configuración por curso, participantes, plantillas, emitidos y verificación pública.
 */
import type { GroupRef } from '@/lib/api/types';

export type { GroupRef };

/**
 * Type: Outcome
 *
 * Estado de un participante frente a un tipo de certificado (`Outcome` del servidor).
 */
export type Outcome = 'NOT_ENABLED' | 'IN_PROGRESS' | 'AWAITING_GRADING' | 'AWAITING_ENDORSEMENT' | 'NOT_REACHED' | 'QUALIFIED';

/**
 * Interface: CertificateSettings
 *
 * `requiredItems`/`requiredAssignments`: obligatorios vivos ahora; `minAttendancePercent` nulo = sin mínimo; `gradedItems`: el libro de
 * calificaciones tiene algo que entra en la nota (sin eso la aprobación no se puede activar).
 */
export interface CertificateSettings {
  participation: boolean; approval: boolean; minAttendancePercent: number | null; minGradePercent: number; requireEndorsement: boolean;
  requiredItems: number; requiredAssignments: number; canConfigure: boolean; gradedItems: boolean;
  /** Plantilla elegida para el curso; nulo = la por defecto de la institución. */
  templateId: string | null;
}
/**
 * Type: SettingsInput
 *
 * Todo se envía siempre: un `PUT` sin `templateId` restablece la plantilla por defecto.
 */
export type SettingsInput = Pick<CertificateSettings, 'participation' | 'approval' | 'minAttendancePercent' | 'minGradePercent' | 'requireEndorsement' | 'templateId'>;

/**
 * Interface: IssuedRef
 *
 * Un certificado emitido tal como lo ven la lista y «Tu certificado»: el vigente o, si no hay, el último revocado.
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
 * `restricted`: quien mira solo ve a los estudiantes de sus paralelos.
 */
export interface ParticipantsView { restricted: boolean; rows: ParticipantRow[] }

/**
 * Type: StateFilter
 *
 * Valores de `state` de la lista; `all` = sin filtro.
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
 * Administración de la institución (`certificate:manage`): plantillas y lista de lo emitido. Estilo visual de una plantilla.
 */
export type TemplateStyle = 'CLASSIC' | 'MODERN' | 'SOBER' | 'BAND';
export const TEMPLATE_STYLES: readonly TemplateStyle[] = ['CLASSIC', 'MODERN', 'SOBER', 'BAND'];
/**
 * Constant: MAX_SIGNATURES
 *
 * Tope de firmas por plantilla (el servidor rechaza más).
 */
export const MAX_SIGNATURES = 3;
export type CertificateKind = 'PARTICIPATION' | 'APPROVAL';

export interface TemplateSignatureView { assetId: string | null; url: string | null; name: string; role: string }
/**
 * Interface: TemplateView
 *
 * `usedBy`: cursos que la usan (los que la eligieron y, si es la por defecto, los activos sin elección).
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
 * Todo se envía siempre: un campo ausente se restablece en el servidor.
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
 * `from`/`to`: días `yyyy-MM-dd` inclusivos; `page` desde 0. Vacío = sin filtro.
 */
export interface IssuedFilter { q: string; status: '' | IssuedStatus; from: string; to: string; page: number }
export const ISSUED_PAGE_SIZE = 25;

/**
 * Type: OrderKind
 *
 * Lo que el servidor admite al emitir a mano (`type`) y en las órdenes en bloque.
 */
export type OrderKind = 'ISSUE_QUALIFIED' | 'REGENERATE';
/**
 * Constant: ORDER_BATCH
 *
 * El servidor admite hasta 500 personas por orden.
 */
export const ORDER_BATCH = 500;
export interface OrderProgress { status: 'PENDING' | 'RUNNING' | 'DONE'; done: number; failed: number; total: number }

/**
 * Interface: MyIssuedCertificate
 *
 * Un renglón de «Mis certificados» (`/api/tenant/me/certificates`): de la foto; `hours` nulo si la plantilla no lo imprimió; `verificationUrl` absoluta.
 */
export interface MyIssuedCertificate {
  id: string; code: string; type: CertificateKind; status: IssuedStatus; courseName: string; hours: number | null; issuedAt: string; issuedOn: string; verificationUrl: string;
}

/**
 * Interface: PublicVerification
 *
 * Fechas `issuedOn`/`revokedOn`: el día impreso en el PDF (zona de la plataforma, `yyyy-MM-dd`); es lo que se muestra, nunca el instante
 * convertido. Lo que ve quien verifica un código (`/api/public/certificates/{code}`); fechas `yyyy-MM-dd` (periodo) o instante (emisión, revocación). */
export interface PublicVerification {
  status: IssuedStatus; type: CertificateKind; participantName: string; nationalIdMasked: string | null; courseName: string; hours: number | null;
  start: string | null; end: string | null; issuedAt: string; issuedOn: string; revokedAt: string | null; revokedOn: string | null; code: string; institution: { name: string; logoUrl: string | null };
}
