import type { ThemeTokens } from '@/lib/theme/schema';

export interface PageResponse<T> { content: T[]; totalElements: number; page: number; size: number }

export interface TenantRegistrationResult {
  tenantId: string;
  slug: string;
  loginUrl: string;
  customDomain: { hostname: string; status: string; txtRecordName: string; txtRecordValue: string } | null;
}

export interface ThemeSummary { code: string; name: string; description: string; tokens: ThemeTokens; enabled: boolean }

export type { TenantInfo } from '@/lib/tenant/types';
