import type { Entitlement } from '@/lib/billing/types';
import type { ThemeTokens } from '@/lib/theme/schema';

/**
 * File: types.ts
 *
 * Shared types for institution, theme, current user and backend errors.
 */

/**
 * Type: TenantStatus
 *
 * Status of an institution in the backend.
 */
export type TenantStatus = 'PENDING' | 'ACTIVE' | 'SUSPENDED';

/**
 * Interface: TenantInfo
 *
 * Institution resolved by host (`GET /api/public/tenant`).
 */
export interface TenantInfo {
  id: string;
  slug: string;
  name: string;
  status: TenantStatus;
  defaultLocale: string;
  supportedLocales: string[];
  primaryHostname: string;
  /** Free-form tenant settings (`TenantInfo.settings` of the backend); `PUT /api/tenant/settings` replaces them. */
  settings?: Record<string, unknown>;
  storage: { publicBaseUrl: string; uploadOrigin: string };
}

/**
 * Interface: ResolvedTheme
 *
 * Effective theme of the institution (`GET /api/public/theme`): tokens already merged with the overrides, logos and custom CSS.
 */
export interface ResolvedTheme {
  themeCode: string;
  tokens: ThemeTokens;
  logoUrl: string | null;
  faviconUrl: string | null;
  customCss: string;
  version: number;
}

/**
 * Interface: MeResponse
 *
 * Current user (`GET /api/auth/me`): `kind` distinguishes an institution user from a platform user; `capabilities` feeds
 * <hasCapability>.
 */
export interface MeResponse {
  id: string;
  kind: 'USER' | 'PLATFORM';
  email: string;
  displayName: string;
  locale: string;
  /** IANA zone of the profile ("UTC" by default); dates are formatted with it (i18n/request.ts). */
  timezone: string;
  roles: string[];
  capabilities: string[];
  /** Entitlement of the institution's plan; null for platform users (they do not belong to an institution). */
  entitlement: Entitlement | null;
  /** The user's own national ID or document, read-only; null if they have none or if they are a platform user. */
  nationalId: string | null;
}

/**
 * Interface: Problem
 *
 * RFC 9457 as emitted by the backend (ProblemAdvice). Besides the standard fields, `code` identifies the domain error and
 * the remaining optional properties are data specific to each code (quotas, withdrawals, PagoPlux, meetings...). See <parseProblem>.
 */
export interface Problem {
  type?: string;
  title?: string;
  status: number;
  detail?: string;
  code?: string;
  errors?: { field: string; message: string }[];
  /** Key of the setting that failed validation (422 of /platform/settings/*), e.g. `meetings.realtimekit.app_id`. */
  field?: string;
  /** Id of the storage probe step that made the save fail (422 `VALIDATION` of PUT /platform/settings/storage), e.g. `multipart`. */
  step?: string;
  /** What is missing to activate PagoPlux (PAGOPLUX_INCOMPLETE): setting keys and, if it is not defined, `app.pagoplux.hash-pepper`. */
  missing?: string[];
  /** Domain properties of the material quota/upload (QUOTA_EXCEEDED, UPLOAD_TOO_LARGE). */
  availableBytes?: number;
  limitBytes?: number;
  maxBytes?: number;
  /** Manual PagoPlux refund (409/422 of `POST /api/platform/payments/{id}/manual-refund`): reason (`REFERENCE_TAKEN` —the reference already belongs to another payment or to another amount—, `EXCEEDS_REFUNDABLE`, `NOT_PAGOPLUX_MEMBERSHIP`, `TENANT_MISMATCH`; and `PAGOPLUX_PREPAID` from the PayPal checkout) and what remains to be refunded. */
  reason?: string;
  refundableCents?: number;
  /** PayPal checkout rejected by a current prepaid PagoPlux plan (409 BILLING_STATE, `reason` `PAGOPLUX_PREPAID`): end of the paid period. */
  periodEnd?: string;
  /** Withdrawals (WITHDRAWAL_INSUFFICIENT, WITHDRAWAL_BELOW_MIN). */
  availableCents?: number;
  minCents?: number;
  /** Domain properties of PLAN_LIMIT_REACHED (the plan's user cap, when creating a user). */
  maxUsers?: number;
  used?: number;
  planCode?: string;
  /** Seconds to wait for a 429 `RATE_LIMITED`: from the body, or from the `Retry-After` header if the body does not carry it (`parseProblem`). */
  retryAfterSeconds?: number;
  /** Domain properties of MEETING_CLOSED (meeting window, ISO UTC). */
  opensAt?: string;
  closesAt?: string;
  /** CONFLICT of a quiz preview: the user's own real attempt that is still in progress (the screen offers to open it). */
  attemptId?: string;
  /** 409 `PAYMENT_IN_PROGRESS` when creating a PagoPlux order: the order already claimed or being settled for the same reference (`/pagar` resumes it). */
  intentId?: string;
}
