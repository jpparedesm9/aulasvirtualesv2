import 'server-only';
import { getTenant, getTheme } from '@/lib/tenant/server';

/**
 * Interface: VerificationBrand
 *
 * Nombre y logotipo con que se rotula una página de verificación.
 */
export interface VerificationBrand { name: string; logoUrl: string | null }

/**
 * Constant: PLATFORM_BRAND
 *
 * Marca neutra de la plataforma: la de las páginas de verificación cuando la institución no se resuelve (suspendida o desconocida).
 */
export const PLATFORM_BRAND: VerificationBrand = { name: 'Aulas Virtuales', logoUrl: null };

/**
 * Function: verificationBrand
 *
 * Marca de una página de verificación que no tiene un certificado a la vista (el formulario, el 404, «demasiadas consultas»): la de la
 * institución activa del host o, si no se resuelve, la neutra. Nunca lanza: con la institución suspendida el tenant y el tema dan 404
 * y la verificación sigue funcionando (spec frente C §10).
 */
export async function verificationBrand(host: string): Promise<VerificationBrand> {
  const [tenant, theme] = await Promise.all([getTenant(host).catch(() => null), getTheme(host).catch(() => null)]);
  return tenant ? { name: tenant.name, logoUrl: theme?.logoUrl ?? null } : PLATFORM_BRAND;
}
