import 'server-only';
import { getLocale } from 'next-intl/server';
import { cache } from 'react';
import { z } from 'zod';
import { fetchBackend } from '@/lib/tenant/server';

const schema = z.object({
  active: z.boolean(),
  title: z.string(),
  message: z.string(),
  endsAt: z.string().nullable(),
});

export type MaintenanceState = z.infer<typeof schema>;

const INACTIVE: MaintenanceState = { active: false, title: '', message: '', endsAt: null };

/**
 * Estado de mantenimiento del host (el backend lo resuelve en el idioma recibido; `endsAt` solo si la institución lo muestra).
 * UNA sola clave de caché para todos los llamadores: solo recibe el host y el idioma sale de next-intl (cookie `av_locale` / idioma del tenant,
 * el mismo de la interfaz), nunca de la cabecera cruda del navegador. Así la guardia de sesión, `/`, el marco y `/maintenance` leen la misma entrada
 * de la caché de datos (60 s, etiqueta `site:<host>`) y nunca discrepan: con claves distintas, `/` y `/maintenance` podían ver estados
 * opuestos tras un cambio y redirigirse entre sí. `cache` de React lo une además en una sola lectura por petición. Falla abierto: si el endpoint no responde o devuelve algo inesperado, el sitio sigue funcionando
 * (un mantenimiento roto nunca debe bloquear a todos) y se registra el motivo, sin datos de la petición.
 */
export const getMaintenance = cache(async (host: string): Promise<MaintenanceState> => {
  try {
    const acceptLanguage = await getLocale();
    const res = await fetchBackend('/api/public/site/maintenance', { host, acceptLanguage, next: { revalidate: 60, tags: [`site:${host}`] } });
    if (!res.ok) throw new Error(`maintenance lookup failed: ${res.status}`);
    return schema.parse(await res.json());
  } catch (err) {
    console.error('[site] maintenance state unavailable, assuming inactive:', err instanceof Error ? err.message : 'unknown error');
    return INACTIVE;
  }
});
