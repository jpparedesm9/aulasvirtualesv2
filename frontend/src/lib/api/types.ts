import type { ThemeOverrides, ThemeTokens } from '@/lib/theme/schema';

export interface PageResponse<T> { content: T[]; totalElements: number; page: number; size: number }

export interface TenantRegistrationResult {
  tenantId: string;
  slug: string;
  loginUrl: string;
  customDomain: { hostname: string; status: string; txtRecordName: string; txtRecordValue: string } | null;
  /** Plan activated by the invitation code sent at registration; null if none was sent or it could not be redeemed. */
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
  /** Last sign-in; null = has never signed in. */
  lastLoginAt: string | null;
  /** National ID or document (it appears on the certificate); absent or null = not recorded. */
  nationalId?: string | null;
}

export interface UserWithRoles { user: UserAccount; roles: string[] }

export interface RoleView { id: string; code: string; name: string; archetype: string | null }

/** `POST /api/tenant/users`: the backend does not accept `roles` or `timezone` on create (roles go through `PUT …/roles`). */
export interface CreateUser { username: string; email: string; displayName: string; password: string; locale?: 'es' | 'en' }

export interface PatchUser { displayName?: string; locale?: 'es' | 'en'; timezone?: string; status?: UserStatus;
  /** Up to 30 characters after trimming; `""` clears it. */
  nationalId?: string }

export interface TenantThemeView { themeCode: string; overrides: ThemeOverrides; logoAssetId: string | null; faviconAssetId: string | null; customCss: string; version: number }
export interface ThemeUpdate { themeCode: string; overrides: ThemeOverrides; logoAssetId: string | null; faviconAssetId: string | null; customCss: string }
export interface UploadTicket { assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export interface AssetView { id: string; contentType: string; sizeBytes: number; originalFilename: string; visibility: string; status: string; url: string | null; purpose?: string; ownerUserId?: string | null }
export interface SettingView { key: string; secret: boolean; set: boolean; value: string | null; last4: string | null }
export interface StorageSettings { fields: SettingView[]; configured: boolean }
export interface StorageTestResult { ok: boolean; step: string; message: string; elapsedMs: number }
export type StorageProbeStepId = 'roundtrip' | 'range' | 'list-delete' | 'multipart' | 'presigned' | 'conditional-put' | 'copy' | 'cors'
/** One capability check of the storage probe. `message` is null unless the step failed or is unsupported with a reason. */
export interface StorageProbeStep { step: StorageProbeStepId; required: boolean; outcome: 'OK' | 'FAILED' | 'UNSUPPORTED'; message: string | null; elapsedMs: number }
/** Result of `POST /api/platform/settings/storage/test`: only the steps that ran, in order (the list stops at a failed required step). */
export interface StorageProbeResult { ok: boolean; conditionalPut: boolean; steps: StorageProbeStep[]; elapsedMs: number }
export interface AuditEntry { id: string; at: string; actor: string; actorEmail: string | null; action: string; key: string | null; detail: string | null }

// ---- catalog and enrolment (backend: catalog / enrollment)
export interface CategoryDto { id: string; parentId: string | null; name: string; idNumber: string | null; description: string; visible: boolean; sortOrder: number }
export type GroupMode = 'NONE' | 'VISIBLE' | 'SEPARATE';
/** Minimal group, as referenced by participants, methods and events. */
export interface GroupRef { id: string; name: string }
export interface CourseDto { id: string; categoryId: string | null; shortName: string; fullName: string; idNumber: string | null; summary: string; visible: boolean; startAt: string | null; endAt: string | null; groupMode: GroupMode; periodId: string | null; readOnly: boolean;
  /** Duration in hours (multiples of 0.5); null/absent = no hours. */
  hours?: number | null }
/**
 * What the requester can do in the course. In a read-only course (`readOnly`) the writes drop to `false`; `canViewAsEditor`
 * (has `course:update`) does not drop: it decides only reads (seeing the content and drafts as an editor without being enrolled).
 */
export interface CourseAccess { readOnly: boolean; canViewAsEditor: boolean; canUpdate: boolean; canDelete: boolean; canViewEnrolments: boolean; canManageEnrolments: boolean; canConfigureEnrolments: boolean; canManageGroups: boolean; canIssueCertificates: boolean; /** `assignment:grade`: opens «Calificaciones»; does not drop with the period closed (the cells do). */ canGrade: boolean; /** `grades:viewall`: sees the gradebook without grading. */ canViewAllGrades: boolean }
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

// ---- backups (backend: backup)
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

// ---- course material (spec 2026-10-07 material-de-curso-y-bunny)
export type ItemKind = 'PAGE' | 'FILE' | 'LINK' | 'VIDEO' | 'FORUM' | 'ASSIGNMENT' | 'QUIZ' | 'SCORM';
/** Section of the item within its unit (spec 2026-11-04 course by units). */
export type ItemBlock = 'RESOURCES' | 'ACTIVITIES' | 'ASSESSMENT' | 'PROJECT' | 'LIVE';
export type PublicationStatus = 'DRAFT' | 'PUBLISHED' | 'SCHEDULED';
export type MediaProvider = 'BUNNY' | 'YOUTUBE' | 'S3' | 'VIDEO_SERVICE';
export type VideoStatus = 'CREATED' | 'UPLOADING' | 'PROCESSING' | 'READY' | 'FAILED';
export interface MaterialFileInfo { assetId: string; filename: string; contentType: string; sizeBytes: number }
export interface MaterialVideoInfo { videoId: string; provider: MediaProvider; externalId: string; status: VideoStatus; durationSeconds: number | null; thumbnailUrl: string | null; embedUrl: string | null;
  /** The video has a transcript and summary («Transcrito» badge, knowledge panel; spec VIDEO_SERVICE §3.9). The backend always sends it. */
  hasKnowledge?: boolean;
  /** Video service analysis (`VIDEO_SERVICE` only): `queued`/`running` = «Transcribiendo…»; `none`/`failed` = it can be requested. `null`/absent = not applicable. */
  analysisStatus?: VideoAnalysisStatus | null;
  /** Subtitle languages (already sanitized codes; `VIDEO_SERVICE` only). It may come empty or absent. */
  subtitleLanguages?: string[];
  /** The video has a storyboard (only carried: the UI does not show it). */
  storyboard?: boolean }
export type VideoAnalysisStatus = 'none' | 'queued' | 'running' | 'ready' | 'failed';
export interface MaterialItemDto {
  id: string; sectionId: string; kind: ItemKind;
  /** Section of the unit; the backend always sends it. */
  block: ItemBlock;
  title: string; position: number; status: PublicationStatus; publishAt: string | null;
  visibleToStudents: boolean; file: MaterialFileInfo | null; link: { url: string } | null; video: MaterialVideoInfo | null;
  /** VIDEO only: it will be published by itself when the video is ready (phase 2). */
  publishWhenReady?: boolean;
  /** Counts towards the certificate; absent counts as mandatory (the server marks it so by default). Pages are not marked. */
  requiredForCertificate?: boolean;
}
/** Video knowledge (GET …/items/{itemId}/knowledge, spec VIDEO_SERVICE §3.9): text written by a model, always rendered as plain text. */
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
/** Result of GET …/courses/{courseId}/videos/search. */
export interface VideoSearchHit { itemId: string; itemTitle: string; chunkId: string; kind: VideoChunkKind; chapter: number | null; startSec: number; endSec: number; snippet: string; score: number }
export interface MaterialSectionDto { id: string; title: string; summary: string; position: number; status: PublicationStatus; publishAt: string | null; visibleToStudents: boolean; items: MaterialItemDto[] }
export interface CourseMaterialDto { courseId: string; canEdit: boolean; sections: MaterialSectionDto[] }
export interface MaterialQuotaDto { fileBytesUsed: number; fileBytesLimit: number; maxFileBytes: number; videoBytesUsed: number; videoBytesLimit: number; maxVideoBytes: number;
  /** Destination of new videos (S3 by default; BUNNY with permission and Bunny configured). */ videoProvider?: 'S3' | 'BUNNY' | 'VIDEO_SERVICE' }
export interface QuotaDefaultsDto { fileBytesLimit: number; maxFileBytes: number; videoBytesLimit: number; maxVideoBytes: number }
export interface TenantQuotaDto { tenantId: string; fileBytesLimit: number | null; maxFileBytes: number | null; effectiveFileBytesLimit: number; effectiveMaxFileBytes: number; fileBytesUsed: number;
  videoBytesLimit: number | null; maxVideoBytes: number | null; effectiveVideoBytesLimit: number; effectiveMaxVideoBytes: number; videoBytesUsed: number }
/** Bunny (TUS) ticket of POST …/material/video-uploads and of …/video-upload/renew: `videoId` is Bunny's GUID; `expire` in Unix seconds. */
export interface VideoUploadTicket { provider?: 'BUNNY'; itemId: string; videoId: string; libraryId: string; endpoint: string; signature: string; expire: number; collectionId: string }
/** S3 ticket (ADR-0028): presigned PUT (10 min) with `headers` and then POST …/items/{itemId}/video-upload/complete. */
export interface S3VideoUploadTicket { provider: 'S3'; itemId: string; assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
/** Own video service ticket (spec 2026-10-27 §6): presigned PUT with exact `headers` and then …/video-upload/complete. */
export interface VideoServiceVideoUploadTicket { provider: 'VIDEO_SERVICE'; itemId: string; videoId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export type VideoUploadResponse = VideoUploadTicket | S3VideoUploadTicket | VideoServiceVideoUploadTicket;
/** Player: `iframe` (signed Bunny / YouTube, in `embedUrl`) or `file` (S3, 1 h presigned `url`). Without `type` (previous backend) = iframe. */
export interface PlaybackDto { type?: 'iframe' | 'file'; embedUrl: string | null; url?: string | null; expiresAt: string | null;
  /** iframe only: who talks over postMessage; the backend sets `base` and `playerOrigin` for the video service (null for the rest). */
  protocol?: 'bunny' | 'youtube' | 'video-service' | null; base?: string | null; playerOrigin?: string | null }
/** Video provider of an institution (portal). `videoProvider` = explicit choice (null = platform default); `effectiveProvider` = actual destination of new videos. */
export type VideoProviderChoice = 'S3' | 'BUNNY' | 'VIDEO_SERVICE';
export interface VideoProviderDto {
  tenantId: string; videoProvider: VideoProviderChoice | null; effectiveProvider: VideoProviderChoice; bunnyConfigured: boolean; videoServiceConfigured: boolean;
  /** Technical caps of a video (bytes) in S3 and in the video service. */ s3MaxVideoBytes: number; videoServiceMaxVideoBytes: number }
export interface BunnySettings { fields: SettingView[]; configured: boolean; webhookUrl: string; cdnOrigin: string; playbackReady: boolean; webhookReady: boolean }
export type BunnyTestResult = StorageTestResult
/** Google and Microsoft credentials (GET/PUT /api/platform/settings/sso). The secrets never travel: only `secretSet`. */
export interface SsoSettings {
  google: { clientId: string; secretSet: boolean };
  microsoft: { clientId: string; secretSet: boolean; secretExpiresAt: string | null; expiresSoon: boolean };
  /** Redirect URIs registered in each app (the backend builds them from app.sso.callback-base-url). */
  redirectUris: Record<SsoProviderCode, string>;
}
export type SsoProviderCode = 'google' | 'microsoft';
export interface SsoTestResult { ok: boolean; detail: string }
/** Settings of the own video service (GET/PUT /api/platform/settings/video-service). */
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
/** RealtimeKit settings (GET/PUT /api/platform/settings/realtimekit). `webhookUrl` is null if the backend does not know its public URL. */
export interface RealtimeKitSettings { fields: SettingView[]; configured: boolean; webhookUrl: string | null }
/** `apiOk`: the RealtimeKit API responds. `inboxOk`: the BACKEND reaches the inbox with its own storage credentials (the typed inbox keys are not exercised). */
export type RealtimeKitTestError = 'not-configured' | 'api-unreachable' | 'inbox-unreachable'
/** `inboxOk` is `null` (or absent) when no inbox bucket is configured: nothing was probed. */
export interface RealtimeKitTestResult { apiOk: boolean; inboxOk?: boolean | null; error: RealtimeKitTestError | null }
/** Meeting provider of the platform (`meetings.provider`) or of one institution. */
export type MeetingProvider = 'REALTIMEKIT' | 'NEXORA'
/**
 * Online meetings state of an institution's platform (GET/PUT /api/platform/tenants/{id}/meetings). `provider` is what was assigned
 * to the institution (null = the platform's default); `effectiveProvider` is the one new meetings really use. The PUT replaces the whole
 * state: it must always carry both `enabled` and `provider`.
 */
export interface MeetingsDto { tenantId: string; enabled: boolean; provider: MeetingProvider | null; effectiveProvider: MeetingProvider }
/** Nexora settings (GET/PUT /api/platform/settings/nexora). It never carries the key or the webhook secret; `baseUrl` is empty when the default applies. */
export interface NexoraSettings { configured: boolean; apiKeySet: boolean; baseUrl: string; webhookUrl: string; connected: boolean; provider: MeetingProvider }
/** Answer of «Probar conexión» and «Conectar» (POST …/nexora/test, …/nexora/connect): `error` is a fixed code (INVALID_KEY, TENANT_SUSPENDED…, `not-configured`) or null. */
export interface NexoraTestResult { ok: boolean; error: string | null }
export interface OriginsSyncResult { origins: string[]; max: number; changed: boolean; overflow: boolean }

// ---- outgoing mail (backend: mail)
export type MailProvider = 'cloudflare' | 'brevo' | 'log';
/** `provider` = the effective one (with no stored provider: «cloudflare» if it is complete, otherwise «log»); `configured` = it really sends and lacks nothing. */
export interface MailSettings { fields: SettingView[]; provider: MailProvider; configured: boolean; missing: string[] }
export type MailTestResult = StorageTestResult

// ---- accessibility (backend: site)
/** Contact of the accessibility statement; null = not configured (the public statement does not exist). */
export interface AccessibilitySettings { contactEmail: string | null }

// ---- artificial intelligence (backend: ai)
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

/** Maintenance state of the institution (`GET|PUT /api/tenant/site/maintenance`). Texts per language; ISO-8601 dates (UTC instants). */
export interface MaintenanceView {
  enabled: boolean;
  title: Record<string, string>;
  message: Record<string, string>;
  startsAt: string | null;
  endsAt: string | null;
  showEndsAt: boolean;
  /** Platform hold: the institution stays in maintenance and its administrator cannot lift it. */
  platformHold: boolean;
  platformHoldMessage: string | null;
  /** Effective state computed by the backend at the time of the response. */
  active: boolean;
}
/** Platform hold of an institution (`GET|PUT /api/platform/tenants/{id}/maintenance`). */
export interface PlatformHoldDto { hold: boolean; message: string | null }

/** Notices (`/api/tenant/notifications`): mirror of the backend DTOs. */
export type NotificationMode = 'ALL' | 'IN_APP' | 'NONE';
export interface NotificationItem { id: string; type: string; title: string; body: string; link: string | null; courseId: string | null; createdAt: string; read: boolean }
export interface NotificationPage { items: NotificationItem[]; nextCursor: string | null }
/** Preferences (`/api/tenant/notifications/preferences`): `mode` is the user's exception or, without it, the default value. */
export interface NotificationPrefType { code: string; label: string; description: string; mandatory: boolean; defaultMode: NotificationMode; mode: NotificationMode }
export interface NotificationPrefs { types: NotificationPrefType[]; courses: { courseId: string; mode: NotificationMode }[] }
export interface UnreadCount { count: number }

// ---- portal billing (backend: billing, `BillingDtos` and `PlatformBillingQueries`)
export type BillingPlanKind = 'FREE' | 'TIERED' | 'COMMUNITY';
export type BillingPeriod = 'MONTHLY' | 'ANNUAL';
export type BillingSource = 'PAYPAL' | 'COUPON' | 'MANUAL';
export type BillingSubscriptionStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';

/** `GET|PUT /api/platform/settings/paypal`. */
export interface PayPalSettings { fields: SettingView[]; mode: 'sandbox' | 'live'; configured: boolean; webhookConfigured: boolean; webhookUrl: string }
export interface PayPalTestResult { ok: boolean; message: string; elapsedMs: number }
export interface WebhookRegistration { webhookId: string; url: string; created: boolean }
/**
 * `GET|PUT /api/platform/settings/pagoplux` (backend: `PagoPluxView`). `enabled` is the stored switch and `ready`, that nothing is missing
 * to charge; PagoPlux charges only with both. `missing` mixes setting keys (`fields[].key`) with the environment property
 * `app.pagoplux.hash-pepper`, which is not a form field.
 */
export interface PagoPluxSettings { fields: SettingView[]; ready: boolean; enabled: boolean; missing: string[]; webhookUrl: string }
/** `POST /api/platform/settings/pagoplux/test`: checks what is stored without calling PagoPlux. */
export interface PagoPluxTestResult { ok: boolean; missing: string[] }
/** Catalog plan for the portal (`/api/platform/billing/plans`), with the state of its plans in PayPal. */
/** Null quotas = no limit; `commissionPct` null = the global commission of the settings (ADR-0101). */
export interface BillingPlanView {
  id: string; code: string; name: string; kind: BillingPlanKind; maxUsers: number | null; monthlyPriceCents: number; annualPriceCents: number;
  annualAllowed: boolean; active: boolean; sortOrder: number; description: string | null; paypalMonthlyReady: boolean; paypalAnnualReady: boolean;
  aiCallsMonth: number | null; meetingMinutesMonth: number | null; recordingMinutesMonth: number | null; transcriptionMinutesMonth: number | null;
  videoGb: number | null; commissionPct: number | null; customDomain: boolean;
}
/** `withdrawalCommissionPct` integer (0–50), `withdrawalMinCents` in cents and `contactEmail` null if there is no billing mail. */
/** `annualDiscountPct` is informative: it is derived from `annualFreeMonths` (annual price = monthly × (12 − months)). */
export interface BillingSettingsView {
  annualDiscountPct: number; annualFreeMonths: number; graceDays: number; salesContactUrl: string | null; withdrawalCommissionPct: number; withdrawalMinCents: number;
  contactEmail: string | null; holdDays: number;
}
/** `grantDays` null = gifts one period of the plan; `recipientEmail`/`sentAt`/`batchId` only on coupons sent by mail. */
export interface CouponView {
  id: string; code: string; planCode: string | null; period: BillingPeriod; maxRedemptions: number; redeemedCount: number;
  expiresAt: string | null; active: boolean; note: string | null; createdAt: string;
  grantDays: number | null; recipientEmail: string | null; sentAt: string | null; batchId: string | null;
}
export interface CouponBatchResult { batchId: string; created: number; sent: number; failed: string[]; invalid: string[]; coupons: CouponView[] }
/** Current subscription of an institution (or FREE: `period`, `source`, `status` and `currentPeriodEnd` null). */
export interface TenantBillingRow {
  tenantId: string; slug: string; name: string; planCode: string; period: BillingPeriod | null; source: BillingSource | null;
  status: BillingSubscriptionStatus | null; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean; maxUsers: number | null;
}
export interface TenantSubscriptionRow { tenant: TenantBillingRow; usedUsers: number; exempt: boolean }
export interface PaymentRow {
  id: string; tenantId: string; tenantSlug: string; planCode: string | null; amountCents: number;
  status: 'COMPLETED' | 'REFUNDED'; paidAt: string; refundedAt: string | null;
}
/** Subscription as the portal sees it: adds the internal note (e.g. the invoice of a manual subscription). */
export interface PlatformSubscriptionView {
  id: string; planCode: string | null; planName: string | null; period: BillingPeriod; source: BillingSource; status: BillingSubscriptionStatus;
  effectiveFrom: string; currentPeriodStart: string | null; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean; note: string | null;
  /** Cancellation data: origin and reason (null if it was not requested). */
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
