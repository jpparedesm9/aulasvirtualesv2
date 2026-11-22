import 'server-only';
import { getTenant, getTheme } from '@/lib/tenant/server';

/**
 * Interface: VerificationBrand
 *
 * Name and logo that label a verification page.
 */
export interface VerificationBrand { name: string; logoUrl: string | null }

/**
 * Constant: PLATFORM_BRAND
 *
 * Neutral platform brand: the one on verification pages when the institution does not resolve (suspended or unknown).
 */
export const PLATFORM_BRAND: VerificationBrand = { name: 'Aulas Virtuales', logoUrl: null };

/**
 * Function: verificationBrand
 *
 * Brand of a verification page that has no certificate in view (the form, the 404, «demasiadas consultas»): the one of the host's
 * active institution or, if it does not resolve, the neutral one. Never throws: with the institution suspended the tenant and the theme give 404
 * and verification keeps working (spec frente C §10).
 */
export async function verificationBrand(host: string): Promise<VerificationBrand> {
  const [tenant, theme] = await Promise.all([getTenant(host).catch(() => null), getTheme(host).catch(() => null)]);
  return tenant ? { name: tenant.name, logoUrl: theme?.logoUrl ?? null } : PLATFORM_BRAND;
}
