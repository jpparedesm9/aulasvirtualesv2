import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';

const TIMEOUT_MS = 2000;

/**
 * Correo de contacto de la declaración de accesibilidad, o null si la plataforma no lo ha configurado. Nunca se cachea: al vaciarlo,
 * el enlace del pie del acceso y la propia página desaparecen en la siguiente carga. Cualquier respuesta que no sea 200 con un correo
 * (404 de un backend anterior, error, red caída, plazo de 2 s vencido) cuenta como «sin contacto»: la declaración es opcional y no debe romper el acceso.
 */
export async function getAccessibilityContact(host: string): Promise<string | null> {
  try {
    const res = await fetchBackend('/api/public/accessibility', { host, cache: 'no-store', signal: AbortSignal.timeout(TIMEOUT_MS) });
    if (res.status !== 200) return null;
    const body = (await res.json()) as { contactEmail?: unknown };
    return typeof body.contactEmail === 'string' && body.contactEmail.trim() ? body.contactEmail.trim() : null;
  } catch {
    return null;
  }
}
