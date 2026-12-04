import type { ThemeOverrides, ThemeTokens } from '@/lib/theme/schema';

export interface PageResponse<T> { content: T[]; totalElements: number; page: number; size: number }

export interface TenantRegistrationResult {
  tenantId: string;
  slug: string;
  loginUrl: string;
  customDomain: { hostname: string; status: string; txtRecordName: string; txtRecordValue: string } | null;
  /** Plan activado por el código de invitación enviado en el registro; nulo si no se envió o no se pudo canjear. */
  coupon?: { planCode: string; planName: string; until: string } | null;
}

export interface ThemeSummary { code: string; name: string; description: string; tokens: ThemeTokens; enabled: boolean }

export type { TenantInfo } from '@/lib/tenant/types';
import type { CancelOrigin, CreditView, Entitlement } from '@/lib/billing/types';
export type { CreditView, Entitlement };

export interface DomainView {
  id: string;
  hostname: string;
  kind: 'SUBDOMAIN' | 'CUSTOM';
  primary: boolean;
  verificationStatus: 'PENDING' | 'VERIFIED';
  txtRecordName: string | null;
  txtRecordValue: string | null;
  verifiedAt: string | null;
}

export type UserStatus = 'PENDING' | 'ACTIVE' | 'SUSPENDED';

export interface UserAccount {
  id: string;
  tenantId: string;
  username: string;
  email: string;
  displayName: string;
  status: UserStatus;
  locale: string;
  timezone: string | null;
  authMethod: string;
  locked: boolean;
  /** Último inicio de sesión; nulo = nunca ha entrado. */
  lastLoginAt: string | null;
  /** Cédula o documento (sale en el certificado); ausente o nulo = sin registrar. */
  nationalId?: string | null;
}

export interface UserWithRoles { user: UserAccount; roles: string[] }

export interface RoleView { id: string; code: string; name: string; archetype: string | null }

/** `POST /api/tenant/users`: el backend no acepta `roles` ni `timezone` al crear (los roles van por `PUT …/roles`). */
export interface CreateUser { username: string; email: string; displayName: string; password: string; locale?: 'es' | 'en' }

export interface PatchUser { displayName?: string; locale?: 'es' | 'en'; timezone?: string; status?: UserStatus;
  /** Hasta 30 caracteres tras recortar; `""` la borra. */
  nationalId?: string }

export interface TenantThemeView { themeCode: string; overrides: ThemeOverrides; logoAssetId: string | null; faviconAssetId: string | null; customCss: string; version: number }
export interface ThemeUpdate { themeCode: string; overrides: ThemeOverrides; logoAssetId: string | null; faviconAssetId: string | null; customCss: string }
export interface UploadTicket { assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export interface AssetView { id: string; contentType: string; sizeBytes: number; originalFilename: string; visibility: string; status: string; url: string | null; purpose?: string; ownerUserId?: string | null }
export interface SettingView { key: string; secret: boolean; set: boolean; value: string | null; last4: string | null }
export interface StorageSettings { fields: SettingView[]; configured: boolean }
export interface StorageTestResult { ok: boolean; step: string; message: string; elapsedMs: number }
export interface AuditEntry { id: string; at: string; actor: string; actorEmail: string | null; action: string; key: string | null; detail: string | null }

// ---- catálogo y matrícula (backend: catalog / enrollment)
export interface CategoryDto { id: string; parentId: string | null; name: string; idNumber: string | null; description: string; visible: boolean; sortOrder: number }
export type GroupMode = 'NONE' | 'VISIBLE' | 'SEPARATE';
/** Paralelo mínimo, como lo referencian participantes, métodos y eventos. */
export interface GroupRef { id: string; name: string }
export interface CourseDto { id: string; categoryId: string | null; shortName: string; fullName: string; idNumber: string | null; summary: string; visible: boolean; startAt: string | null; endAt: string | null; groupMode: GroupMode; periodId: string | null; readOnly: boolean;
  /** Duración en horas (múltiplos de 0,5); nulo/ausente = sin horas. */
  hours?: number | null }
/**
 * Qué puede hacer quien pregunta en el curso. En un curso de solo lectura (`readOnly`) las escrituras bajan a `false`; `canViewAsEditor`
 * (tiene `course:update`) no baja: decide solo lecturas (ver el contenido y los borradores como editor sin estar matriculado).
 */
export interface CourseAccess { readOnly: boolean; canViewAsEditor: boolean; canUpdate: boolean; canDelete: boolean; canViewEnrolments: boolean; canManageEnrolments: boolean; canConfigureEnrolments: boolean; canManageGroups: boolean; canIssueCertificates: boolean; /** `assignment:grade`: abre «Calificaciones»; no baja con el periodo cerrado (las celdas sí). */ canGrade: boolean; /** `grades:viewall`: ve el libro sin calificar. */ canViewAllGrades: boolean }
export type MethodType = 'MANUAL' | 'SELF' | 'COHORT' | 'MEMBERSHIP';
export type ExpiryAction = 'SUSPEND' | 'UNENROL';
export interface EnrolMethodDto {
  id: string; type: MethodType; name: string; enabled: boolean; roleCode: string; periodSeconds: number | null;
  availableFrom: string | null; availableTo: string | null; hasKey: boolean; maxEnrolled: number | null; cohortId: string | null;
  expiryAction: ExpiryAction; removedAction: ExpiryAction; groupId: string | null;
}
export interface UserRef { id: string; displayName: string; username: string; email: string }
export interface ParticipantDto {
  enrollmentId: string; user: UserRef; roleCode: string; status: 'ACTIVE' | 'SUSPENDED'; effective: boolean; startsAt: string | null; endsAt: string | null;
  methodId: string; methodType: MethodType | null; methodName: string | null; createdAt: string; groups: GroupRef[];
}
export interface EnrollmentDto { id: string; userId: string; roleCode: string; status: 'ACTIVE' | 'SUSPENDED'; effective: boolean; startsAt: string | null; endsAt: string | null }
export interface EnrollableUser { user: UserRef; enrolled: boolean }
export interface CourseRole { code: string; name: string; archetype: string }
export interface MyCourse { course: { id: string; categoryId: string | null; shortName: string; fullName: string; summary: string; visible: boolean; startAt: string | null; endAt: string | null; periodId: string | null; readOnly: boolean }; roles: string[]; endsAt: string | null }
export interface SelfOption { methodId: string; name: string; requiresKey: boolean; open: boolean; full: boolean; enrolled: boolean; availableFrom: string | null; availableTo: string | null }
export interface ImportResult { line: number; login: string; outcome: 'CREATED' | 'UPDATED' | 'ERROR'; message: string | null }
export interface CohortDto { id: string; name: string; idNumber: string | null; description: string; memberCount: number; periodId: string | null }
export interface CohortMember { userId: string; displayName: string; username: string; email: string; addedAt: string }
export interface CohortAddResult { added: string[]; alreadyMembers: string[]; unknownLogins: string[] }

// ---- respaldos (backend: backup)
export type BackupKind = 'BACKUP' | 'RESTORE' | 'IMPORT';
export type BackupStatus = 'AWAITING_UPLOAD' | 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED';
export interface BackupJob {
  id: string; kind: BackupKind; trigger: 'MANUAL' | 'SCHEDULED' | 'PRE_RESTORE'; status: BackupStatus; includeFiles: boolean; filename: string | null;
  sizeBytes: number | null; sha256: string | null; sourceJobId: string | null; schemaVersion: string | null; stats: Record<string, unknown>;
  error: string | null; createdBy: string | null; createdAt: string; startedAt: string | null; finishedAt: string | null;
}
export interface BackupPolicy { enabled: boolean; intervalHours: number; keepLast: number; includeFiles: boolean; nextRunAt: string | null }
export interface BackupUploadTicket { jobId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export interface BackupDownload { url: string; expiresAt: string; filename: string }

// ---- material de curso (spec 2026-10-07 material-de-curso-y-bunny)
export type ItemKind = 'PAGE' | 'FILE' | 'LINK' | 'VIDEO' | 'FORUM' | 'ASSIGNMENT' | 'QUIZ' | 'SCORM';
/** Apartado del ítem dentro de su unidad (spec 2026-11-04 curso por unidades). */
export type ItemBlock = 'RESOURCES' | 'ACTIVITIES' | 'ASSESSMENT' | 'PROJECT' | 'LIVE';
export type PublicationStatus = 'DRAFT' | 'PUBLISHED' | 'SCHEDULED';
export type MediaProvider = 'BUNNY' | 'YOUTUBE' | 'S3' | 'VIDEO_SERVICE';
export type VideoStatus = 'CREATED' | 'UPLOADING' | 'PROCESSING' | 'READY' | 'FAILED';
export interface MaterialFileInfo { assetId: string; filename: string; contentType: string; sizeBytes: number }
export interface MaterialVideoInfo { videoId: string; provider: MediaProvider; externalId: string; status: VideoStatus; durationSeconds: number | null; thumbnailUrl: string | null; embedUrl: string | null;
  /** El vídeo tiene transcripción y resumen (insignia «Transcrito», panel de conocimiento; spec VIDEO_SERVICE §3.9). El backend siempre lo envía. */
  hasKnowledge?: boolean;
  /** Análisis del servicio de vídeo (solo `VIDEO_SERVICE`): `queued`/`running` = «Transcribiendo…»; `none`/`failed` = se puede pedir. `null`/ausente = no aplica. */
  analysisStatus?: VideoAnalysisStatus | null;
  /** Idiomas de los subtítulos (códigos ya saneados; solo `VIDEO_SERVICE`). Puede venir vacío o ausente. */
  subtitleLanguages?: string[];
  /** El vídeo tiene storyboard (solo se transporta: la UI no lo muestra). */
  storyboard?: boolean }
export type VideoAnalysisStatus = 'none' | 'queued' | 'running' | 'ready' | 'failed';
export interface MaterialItemDto {
  id: string; sectionId: string; kind: ItemKind;
  /** Apartado de la unidad; el backend siempre lo envía. */
  block: ItemBlock;
  title: string; position: number; status: PublicationStatus; publishAt: string | null;
  visibleToStudents: boolean; file: MaterialFileInfo | null; link: { url: string } | null; video: MaterialVideoInfo | null;
  /** Solo VIDEO: se publicará solo cuando el vídeo esté listo (fase 2). */
  publishWhenReady?: boolean;
  /** Cuenta para el certificado; ausente cuenta como obligatorio (el servidor lo marca así por defecto). Las páginas no se marcan. */
  requiredForCertificate?: boolean;
}
/** Conocimiento del vídeo (GET …/items/{itemId}/knowledge, spec VIDEO_SERVICE §3.9): texto escrito por un modelo, siempre se pinta como texto plano. */
export interface VideoKnowledgeChapter { index: number; title: string; startSec: number; endSec: number; summary: string; keyPoints: string[]; frameRefs: unknown[] }
export interface VideoKnowledgeDto {
  videoId: string; arev: number; language: string | null; outputLanguage: string; durationSec: number;
  summary: { oneLine: string; paragraph: string; detailed: string };
  chapters: VideoKnowledgeChapter[];
  concepts: { term: string; definition: string; firstSeenSec: number; chapter: number }[];
  highlights: { sec: number; title: string; why: string }[];
  questions: { sec: number; text: string }[];
  transcript: { segments: { start: number; end: number; text: string }[] };
  hasMarkdown: boolean;
}
export type VideoChunkKind = 'transcript' | 'visual' | 'chapter' | 'summary' | 'concept';
/** Resultado de GET …/courses/{courseId}/videos/search. */
export interface VideoSearchHit { itemId: string; itemTitle: string; chunkId: string; kind: VideoChunkKind; chapter: number | null; startSec: number; endSec: number; snippet: string; score: number }
export interface MaterialSectionDto { id: string; title: string; summary: string; position: number; status: PublicationStatus; publishAt: string | null; visibleToStudents: boolean; items: MaterialItemDto[] }
export interface CourseMaterialDto { courseId: string; canEdit: boolean; sections: MaterialSectionDto[] }
export interface MaterialQuotaDto { fileBytesUsed: number; fileBytesLimit: number; maxFileBytes: number; videoBytesUsed: number; videoBytesLimit: number; maxVideoBytes: number;
  /** Destino de los vídeos nuevos (S3 por defecto; BUNNY con permiso y Bunny configurado). */ videoProvider?: 'S3' | 'BUNNY' | 'VIDEO_SERVICE' }
export interface QuotaDefaultsDto { fileBytesLimit: number; maxFileBytes: number; videoBytesLimit: number; maxVideoBytes: number }
export interface TenantQuotaDto { tenantId: string; fileBytesLimit: number | null; maxFileBytes: number | null; effectiveFileBytesLimit: number; effectiveMaxFileBytes: number; fileBytesUsed: number;
  videoBytesLimit: number | null; maxVideoBytes: number | null; effectiveVideoBytesLimit: number; effectiveMaxVideoBytes: number; videoBytesUsed: number }
/** Ticket de Bunny (TUS) de POST …/material/video-uploads y de …/video-upload/renew: `videoId` es el GUID de Bunny; `expire` en segundos Unix. */
export interface VideoUploadTicket { provider?: 'BUNNY'; itemId: string; videoId: string; libraryId: string; endpoint: string; signature: string; expire: number; collectionId: string }
/** Ticket de S3 (ADR-0028): PUT prefirmado (10 min) con `headers` y luego POST …/items/{itemId}/video-upload/complete. */
export interface S3VideoUploadTicket { provider: 'S3'; itemId: string; assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
/** Ticket del servicio de vídeo propio (spec 2026-10-27 §6): PUT prefirmado con `headers` exactos y luego …/video-upload/complete. */
export interface VideoServiceVideoUploadTicket { provider: 'VIDEO_SERVICE'; itemId: string; videoId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export type VideoUploadResponse = VideoUploadTicket | S3VideoUploadTicket | VideoServiceVideoUploadTicket;
/** Reproductor: `iframe` (Bunny firmado / YouTube, en `embedUrl`) o `file` (S3, `url` prefirmada de 1 h). Sin `type` (backend anterior) = iframe. */
export interface PlaybackDto { type?: 'iframe' | 'file'; embedUrl: string | null; url?: string | null; expiresAt: string | null;
  /** Solo iframe: quién habla por postMessage; `base` y `playerOrigin` los fija el backend para el servicio de vídeo (null en el resto). */
  protocol?: 'bunny' | 'youtube' | 'video-service' | null; base?: string | null; playerOrigin?: string | null }
/** Proveedor de vídeo de una institución (portal). `videoProvider` = elección explícita (null = por defecto de la plataforma); `effectiveProvider` = destino real de los vídeos nuevos. */
export type VideoProviderChoice = 'S3' | 'BUNNY' | 'VIDEO_SERVICE';
export interface VideoProviderDto {
  tenantId: string; videoProvider: VideoProviderChoice | null; effectiveProvider: VideoProviderChoice; bunnyConfigured: boolean; videoServiceConfigured: boolean;
  /** Topes técnicos de un vídeo (bytes) en S3 y en el servicio de vídeo. */ s3MaxVideoBytes: number; videoServiceMaxVideoBytes: number }
export interface BunnySettings { fields: SettingView[]; configured: boolean; webhookUrl: string; cdnOrigin: string; playbackReady: boolean; webhookReady: boolean }
export type BunnyTestResult = StorageTestResult
/** Credenciales de Google y Microsoft (GET/PUT /api/platform/settings/sso). Los secretos nunca viajan: solo `secretSet`. */
export interface SsoSettings {
  google: { clientId: string; secretSet: boolean };
  microsoft: { clientId: string; secretSet: boolean; secretExpiresAt: string | null; expiresSoon: boolean };
  /** URIs de redirección que se registran en cada app (las construye el backend desde app.sso.callback-base-url). */
  redirectUris: Record<SsoProviderCode, string>;
}
export type SsoProviderCode = 'google' | 'microsoft';
export interface SsoTestResult { ok: boolean; detail: string }
/** Ajustes del servicio de vídeo propio (GET/PUT /api/platform/settings/video-service). */
export interface OriginsStatus { known: boolean; count: number; max: number; overflow: boolean; failed: boolean; syncedAt: string | null }
export interface VideoServiceSettings {
  fields: SettingView[]; configured: boolean; playbackReady: boolean; webhookReady: boolean; webhookUrl: string; deliveryOrigin: string;
  desiredOrigins: string[]; desiredTotal: number; desiredOverflow: boolean; origins: OriginsStatus; corsRuleJson: string
  projectId: string; deliveryBaseUrl: string; webhookRegistered: boolean }
/** Documents connection (GET/PUT /api/platform/settings/video-service/documents); it never carries the key. */
export interface DocumentsSettings {
  configured: boolean; apiKeySet: boolean; projectId: string; webhookReady: boolean; webhookRegistered: boolean; webhookUrl: string; ocr: boolean }
/** One "Test OCR" run (/api/platform/documents/tests). `durationMs` is null until it ends. */
export interface DocumentTestSummary {
  id: string; filename: string; sizeBytes: number; status: 'SUBMITTING' | 'PROCESSING' | 'READY' | 'FAILED'; ocr: boolean; pages: number | null;
  imageCount: number | null; durationMs: number | null; errorCode: string | null; errorMessage: string | null; createdAt: string }
export interface DocumentTestList { configured: boolean; defaultOcr: boolean; items: DocumentTestSummary[] }
/** Everything a test returned; previews (first 200 KB) and links are null unless it is ready. */
export interface DocumentTestDetail {
  summary: DocumentTestSummary; markdownPreview: string | null; markdownTruncated: boolean; jsonPreview: string | null; jsonTruncated: boolean;
  images: { name: string; url: string }[]; warnings: string[]; markdownUrl: string | null; jsonUrl: string | null }
/** `step`: config | auth | profile | delivery. */
export type VideoServiceTestResult = StorageTestResult
/** Ajustes de RealtimeKit (GET/PUT /api/platform/settings/realtimekit). `webhookUrl` es null si el backend no conoce su URL pública. */
export interface RealtimeKitSettings { fields: SettingView[]; configured: boolean; webhookUrl: string | null }
/** `apiOk`: la API de RealtimeKit responde. `inboxOk`: el BACKEND alcanza la bandeja con sus propias credenciales de almacenamiento (las claves de bandeja escritas no se ejercitan). */
export type RealtimeKitTestError = 'not-configured' | 'api-unreachable' | 'inbox-unreachable'
export interface RealtimeKitTestResult { apiOk: boolean; inboxOk: boolean; error: RealtimeKitTestError | null }
/** Interruptor de reuniones en la plataforma de una institución (GET/PUT /api/platform/tenants/{id}/meetings). */
export interface MeetingsDto { tenantId: string; enabled: boolean }
export interface OriginsSyncResult { origins: string[]; max: number; changed: boolean; overflow: boolean }

// ---- correo saliente (backend: mail)
export type MailProvider = 'cloudflare' | 'brevo' | 'log';
/** `provider` = el efectivo (sin proveedor guardado: «cloudflare» si está completo, si no «log»); `configured` = envía de verdad y no le falta nada. */
export interface MailSettings { fields: SettingView[]; provider: MailProvider; configured: boolean; missing: string[] }
export type MailTestResult = StorageTestResult

// ---- accesibilidad (backend: site)
/** Contacto de la declaración de accesibilidad; null = no configurado (la declaración pública no existe). */
export interface AccessibilitySettings { contactEmail: string | null }

// ---- inteligencia artificial (backend: ai)
export type AiProvider = 'BEDROCK' | 'DEEPINFRA' | 'ANTHROPIC';
export type AiSlot = 'TEACHER' | 'STUDENT' | 'EMBEDDING';
export type AiModelKind = 'CHAT' | 'EMBEDDING';
export interface AiSettings { fields: SettingView[]; bedrockConfigured: boolean; deepInfraConfigured: boolean; anthropicConfigured: boolean }
export type AiTestResult = StorageTestResult
export interface AiModel {
  id: string; provider: AiProvider; kind: AiModelKind; modelId: string; label: string; priceIn: number | null; priceOut: number | null; priceCached: number | null;
  maxConcurrency: number; supportsJson: boolean; dimensions: number | null; extraParams: Record<string, unknown> | null; active: boolean; sortOrder: number;
  notes: string | null; lastTestOk: boolean | null; lastTestAt: string | null; lastTestMs: number | null; assigned: boolean;
}
export type AiModelUpsert = Omit<AiModel, 'id' | 'lastTestOk' | 'lastTestAt' | 'lastTestMs' | 'assigned'>;
export interface AiModelTestResult { ok: boolean; message: string; elapsedMs: number; promptTokens: number; completionTokens: number; jsonHonored: boolean | null }
export interface AiAssignment { slot: AiSlot; primary: AiModel | null; fallbacks: AiModel[]; temperature: number; maxTokens: number | null; ready: boolean }
export interface AiAssignmentUpdate { primaryModelId: string | null; fallbackModelIds: string[]; temperature: number; maxTokens: number | null }
export interface AiModelUsage { provider: AiProvider; modelId: string; calls: number; promptTokens: number; completionTokens: number; cachedTokens: number; costUsd: number; spilloverCalls: number; circuitOpen: boolean; cacheCalls: number; errorCalls: number; p50LatencyMs: number; p95LatencyMs: number; p95QueueMs: number }
export interface AiUsage { days: number; models: AiModelUsage[]; topTenants: { tenantId: string; calls: number; costUsd: number }[]; inFlight: Record<string, number> }

/** Estado de mantenimiento de la institución (`GET|PUT /api/tenant/site/maintenance`). Textos por idioma; fechas ISO-8601 (instantes UTC). */
export interface MaintenanceView {
  enabled: boolean;
  title: Record<string, string>;
  message: Record<string, string>;
  startsAt: string | null;
  endsAt: string | null;
  showEndsAt: boolean;
  /** Retención de plataforma: la institución sigue en mantenimiento y su administrador no puede levantarla. */
  platformHold: boolean;
  platformHoldMessage: string | null;
  /** Estado efectivo calculado por el backend en el momento de la respuesta. */
  active: boolean;
}
/** Retención de plataforma de una institución (`GET|PUT /api/platform/tenants/{id}/maintenance`). */
export interface PlatformHoldDto { hold: boolean; message: string | null }

/** Avisos (`/api/tenant/notifications`): espejo de los DTO del backend. */
export type NotificationMode = 'ALL' | 'IN_APP' | 'NONE';
export interface NotificationItem { id: string; type: string; title: string; body: string; link: string | null; courseId: string | null; createdAt: string; read: boolean }
export interface NotificationPage { items: NotificationItem[]; nextCursor: string | null }
/** Preferencias (`/api/tenant/notifications/preferences`): `mode` es la excepción del usuario o, sin ella, el valor por defecto. */
export interface NotificationPrefType { code: string; label: string; description: string; mandatory: boolean; defaultMode: NotificationMode; mode: NotificationMode }
export interface NotificationPrefs { types: NotificationPrefType[]; courses: { courseId: string; mode: NotificationMode }[] }
export interface UnreadCount { count: number }

// ---- cobros del portal (backend: billing, `BillingDtos` y `PlatformBillingQueries`)
export type BillingPlanKind = 'FREE' | 'TIERED' | 'COMMUNITY';
export type BillingPeriod = 'MONTHLY' | 'ANNUAL';
export type BillingSource = 'PAYPAL' | 'COUPON' | 'MANUAL';
export type BillingSubscriptionStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';

/** `GET|PUT /api/platform/settings/paypal`. */
export interface PayPalSettings { fields: SettingView[]; mode: 'sandbox' | 'live'; configured: boolean; webhookConfigured: boolean; webhookUrl: string }
export interface PayPalTestResult { ok: boolean; message: string; elapsedMs: number }
export interface WebhookRegistration { webhookId: string; url: string; created: boolean }
/**
 * `GET|PUT /api/platform/settings/pagoplux` (backend: `PagoPluxView`). `enabled` es el interruptor guardado y `ready`, que no falta nada
 * para cobrar; PagoPlux cobra solo con las dos cosas. `missing` mezcla claves de ajuste (`fields[].key`) con la propiedad de entorno
 * `app.pagoplux.hash-pepper`, que no es un campo del formulario.
 */
export interface PagoPluxSettings { fields: SettingView[]; ready: boolean; enabled: boolean; missing: string[]; webhookUrl: string }
/** `POST /api/platform/settings/pagoplux/test`: revisa lo guardado sin llamar a PagoPlux. */
export interface PagoPluxTestResult { ok: boolean; missing: string[] }
/** Plan del catálogo para el portal (`/api/platform/billing/plans`), con el estado de sus planes en PayPal. */
/** Cupos nulos = sin límite; `commissionPct` nulo = la comisión global de los ajustes (ADR-0101). */
export interface BillingPlanView {
  id: string; code: string; name: string; kind: BillingPlanKind; maxUsers: number | null; monthlyPriceCents: number; annualPriceCents: number;
  annualAllowed: boolean; active: boolean; sortOrder: number; description: string | null; paypalMonthlyReady: boolean; paypalAnnualReady: boolean;
  aiCallsMonth: number | null; meetingMinutesMonth: number | null; recordingMinutesMonth: number | null; transcriptionMinutesMonth: number | null;
  videoGb: number | null; commissionPct: number | null; customDomain: boolean;
}
/** `withdrawalCommissionPct` entero (0–50), `withdrawalMinCents` en céntimos y `contactEmail` nulo si no hay correo de cobros. */
/** `annualDiscountPct` es informativo: se deriva de `annualFreeMonths` (precio anual = mensual × (12 − meses)). */
export interface BillingSettingsView {
  annualDiscountPct: number; annualFreeMonths: number; graceDays: number; salesContactUrl: string | null; withdrawalCommissionPct: number; withdrawalMinCents: number;
  contactEmail: string | null; holdDays: number;
}
/** `grantDays` nulo = regala un periodo del plan; `recipientEmail`/`sentAt`/`batchId` solo en cupones enviados por correo. */
export interface CouponView {
  id: string; code: string; planCode: string | null; period: BillingPeriod; maxRedemptions: number; redeemedCount: number;
  expiresAt: string | null; active: boolean; note: string | null; createdAt: string;
  grantDays: number | null; recipientEmail: string | null; sentAt: string | null; batchId: string | null;
}
export interface CouponBatchResult { batchId: string; created: number; sent: number; failed: string[]; invalid: string[]; coupons: CouponView[] }
/** Suscripción vigente de una institución (o FREE: `period`, `source`, `status` y `currentPeriodEnd` nulos). */
export interface TenantBillingRow {
  tenantId: string; slug: string; name: string; planCode: string; period: BillingPeriod | null; source: BillingSource | null;
  status: BillingSubscriptionStatus | null; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean; maxUsers: number | null;
}
export interface TenantSubscriptionRow { tenant: TenantBillingRow; usedUsers: number; exempt: boolean }
export interface PaymentRow {
  id: string; tenantId: string; tenantSlug: string; planCode: string | null; amountCents: number;
  status: 'COMPLETED' | 'REFUNDED'; paidAt: string; refundedAt: string | null;
}
/** Suscripción tal como la ve el portal: añade la nota interna (p. ej. la factura de una suscripción manual). */
export interface PlatformSubscriptionView {
  id: string; planCode: string | null; planName: string | null; period: BillingPeriod; source: BillingSource; status: BillingSubscriptionStatus;
  effectiveFrom: string; currentPeriodStart: string | null; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean; note: string | null;
  /** Datos de la baja: origen y motivo (nulos si no se pidió). */
  cancelRequestedAt: string | null; cancelOrigin: CancelOrigin | null; cancelReasonCode: string | null; cancelReasonText: string | null;
}
export interface TenantBillingDetail {
  tenant: TenantSubscriptionRow;
  current: PlatformSubscriptionView | null;
  scheduled: PlatformSubscriptionView | null;
  history: PlatformSubscriptionView[];
  payments: PaymentRow[];
  entitlement: Entitlement;
  exemptionNote: string | null;
  credits: CreditView[];
}
