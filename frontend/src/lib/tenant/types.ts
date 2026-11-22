import type { Entitlement } from '@/lib/billing/types';
import type { ThemeTokens } from '@/lib/theme/schema';

/**
 * File: types.ts
 *
 * Tipos compartidos de institución, tema, usuario actual y errores del backend.
 */

/**
 * Type: TenantStatus
 *
 * Estado de una institución en el backend.
 */
export type TenantStatus = 'PENDING' | 'ACTIVE' | 'SUSPENDED';

/**
 * Interface: TenantInfo
 *
 * Institución resuelta por host (`GET /api/public/tenant`).
 */
export interface TenantInfo {
  id: string;
  slug: string;
  name: string;
  status: TenantStatus;
  defaultLocale: string;
  supportedLocales: string[];
  primaryHostname: string;
  /** Ajustes libres del tenant (`TenantInfo.settings` del backend); `PUT /api/tenant/settings` los reemplaza. */
  settings?: Record<string, unknown>;
  storage: { publicBaseUrl: string; uploadOrigin: string };
}

/**
 * Interface: ResolvedTheme
 *
 * Tema efectivo de la institución (`GET /api/public/theme`): tokens ya fusionados con los overrides, logos y CSS propio.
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
 * Usuario actual (`GET /api/auth/me`): `kind` distingue usuario de institución de usuario de plataforma; `capabilities` alimenta
 * <hasCapability>.
 */
export interface MeResponse {
  id: string;
  kind: 'USER' | 'PLATFORM';
  email: string;
  displayName: string;
  locale: string;
  /** Zona IANA del perfil ("UTC" por defecto); con ella se formatean las fechas (i18n/request.ts). */
  timezone: string;
  roles: string[];
  capabilities: string[];
  /** Derecho del plan de la institución; nulo para usuarios de plataforma (no pertenecen a una institución). */
  entitlement: Entitlement | null;
  /** Cédula o documento del propio usuario, de solo lectura; nula si no tiene o si es de plataforma. */
  nationalId: string | null;
}

/**
 * Interface: Problem
 *
 * RFC 9457 tal como lo emite el backend (ProblemAdvice). Además de los campos estándar, `code` identifica el error de dominio y
 * el resto de propiedades opcionales son datos específicos de cada código (cuotas, retiros, PagoPlux, reuniones...). Ver <parseProblem>.
 */
export interface Problem {
  type?: string;
  title?: string;
  status: number;
  detail?: string;
  code?: string;
  errors?: { field: string; message: string }[];
  /** Clave del ajuste que falló la validación (422 de /platform/settings/*), p. ej. `meetings.realtimekit.app_id`. */
  field?: string;
  /** Lo que falta para activar PagoPlux (PAGOPLUX_INCOMPLETE): claves de ajuste y, si no está definida, `app.pagoplux.hash-pepper`. */
  missing?: string[];
  /** Propiedades de dominio de la cuota/subida de material (QUOTA_EXCEEDED, UPLOAD_TOO_LARGE). */
  availableBytes?: number;
  limitBytes?: number;
  maxBytes?: number;
  /** Reembolso manual de PagoPlux (409/422 de `POST /api/platform/payments/{id}/manual-refund`): motivo (`REFERENCE_TAKEN` —la referencia ya es de otro pago o de otro importe—, `EXCEEDS_REFUNDABLE`, `NOT_PAGOPLUX_MEMBERSHIP`, `TENANT_MISMATCH`; y `PAGOPLUX_PREPAID` del checkout de PayPal) y lo que queda por reembolsar. */
  reason?: string;
  refundableCents?: number;
  /** Checkout de PayPal rechazado por un plan PagoPlux prepago vigente (409 BILLING_STATE, `reason` `PAGOPLUX_PREPAID`): fin del periodo pagado. */
  periodEnd?: string;
  /** Retiros (WITHDRAWAL_INSUFFICIENT, WITHDRAWAL_BELOW_MIN). */
  availableCents?: number;
  minCents?: number;
  /** Propiedades de dominio de PLAN_LIMIT_REACHED (tope de usuarios del plan, al crear un usuario). */
  maxUsers?: number;
  used?: number;
  planCode?: string;
  /** Segundos de espera de un 429 `RATE_LIMITED`: del cuerpo, o de la cabecera `Retry-After` si el cuerpo no lo trae (`parseProblem`). */
  retryAfterSeconds?: number;
  /** Propiedades de dominio de MEETING_CLOSED (ventana de la reunión, ISO UTC). */
  opensAt?: string;
  closesAt?: string;
  /** CONFLICT de la vista previa de un cuestionario: el intento real propio que sigue en curso (la pantalla ofrece abrirlo). */
  attemptId?: string;
  /** 409 `PAYMENT_IN_PROGRESS` al crear un pedido de PagoPlux: el pedido ya reclamado o liquidándose de la misma referencia (`/pagar` lo reanuda). */
  intentId?: string;
}
