import type { ThemeOverrides, ThemeTokens } from '@/lib/theme/schema';

export interface PageResponse<T> { content: T[]; totalElements: number; page: number; size: number }

export interface TenantRegistrationResult {
  tenantId: string;
  slug: string;
  loginUrl: string;
  customDomain: { hostname: string; status: string; txtRecordName: string; txtRecordValue: string } | null;
}

export interface ThemeSummary { code: string; name: string; description: string; tokens: ThemeTokens; enabled: boolean }

export type { TenantInfo } from '@/lib/tenant/types';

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
}

export interface UserWithRoles { user: UserAccount; roles: string[] }

export interface RoleView { id: string; code: string; name: string; archetype: string | null }

/** `POST /api/tenant/users`: el backend no acepta `roles` ni `timezone` al crear (los roles van por `PUT …/roles`). */
export interface CreateUser { username: string; email: string; displayName: string; password: string; locale?: 'es' | 'en' }

export interface PatchUser { displayName?: string; locale?: 'es' | 'en'; timezone?: string; status?: UserStatus }

export interface TenantThemeView { themeCode: string; overrides: ThemeOverrides; logoAssetId: string | null; faviconAssetId: string | null; customCss: string; version: number }
export interface ThemeUpdate { themeCode: string; overrides: ThemeOverrides; logoAssetId: string | null; faviconAssetId: string | null; customCss: string }
export interface UploadTicket { assetId: string; uploadUrl: string; headers: Record<string, string>; expiresAt: string }
export interface AssetView { id: string; contentType: string; sizeBytes: number; originalFilename: string; visibility: string; status: string; url: string | null }
export interface SettingView { key: string; secret: boolean; set: boolean; value: string | null; last4: string | null }
export interface StorageSettings { fields: SettingView[]; configured: boolean }
export interface StorageTestResult { ok: boolean; step: string; message: string; elapsedMs: number }
export interface AuditEntry { id: string; at: string; actor: string; actorEmail: string | null; action: string; key: string | null; detail: string | null }
