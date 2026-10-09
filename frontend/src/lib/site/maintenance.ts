import 'server-only';
import { getLocale } from 'next-intl/server';
import { cache } from 'react';
import { z } from 'zod';
import { fetchBackend } from '@/lib/tenant/server';

const windowSchema = z.object({
  hold: z.boolean(),
  enabled: z.boolean(),
  startsAt: z.string().nullable(),
  endsAt: z.string().nullable(),
});

const schema = z.object({
  active: z.boolean(),
  title: z.string(),
  message: z.string(),
  endsAt: z.string().nullable(),
  /** Ventana cruda (backend actual). Si falta (backend anterior), se confía en `active`. */
  window: windowSchema.optional(),
});

export type MaintenanceState = z.infer<typeof schema>;

const INACTIVE: MaintenanceState = { active: false, title: '', message: '', endsAt: null };

/**
 * Lectura cacheada del estado de mantenimiento del host (el backend lo resuelve en el idioma recibido; `endsAt` solo si la institución lo muestra).
 * UNA sola clave de caché para todos los llamadores: solo recibe el host y el idioma sale de next-intl (cookie `av_locale` / idioma del tenant,
 * el mismo de la interfaz), nunca de la cabecera cruda del navegador. Así la guardia de sesión, `/`, el marco y `/maintenance` leen la misma entrada
 * de la caché de datos (60 s, etiqueta `site:<host>`) y nunca discrepan: con claves distintas, `/` y `/maintenance` podían ver estados
 * opuestos tras un cambio y redirigirse entre sí. `cache` de React lo une además en una sola lectura por petición. Falla abierto: si el endpoint no responde o devuelve algo inesperado, el sitio sigue funcionando
 * (un mantenimiento roto nunca debe bloquear a todos) y se registra el motivo, sin datos de la petición.
 */
const load = cache(async (host: string): Promise<MaintenanceState> => {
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

/**
 * `active` recalculado con el reloj actual a partir de la ventana cruda, con la misma regla que el backend
 * (`hold || (enabled && now >= startsAt && now < endsAt)`): la respuesta cacheada puede tener hasta 60 s, pero el inicio y el fin
 * programados se aplican al instante, igual que en la API (que ya responde 503 en `startsAt`). Si la ventana cambia de estado
 * respecto a la respuesta, el fin estimado público se descarta (no se sabe si la institución quiere mostrarlo).
 */
export function atInstant(s: MaintenanceState, now: number): MaintenanceState {
  const w = s.window;
  if (!w) return s;
  const starts = w.startsAt === null ? null : Date.parse(w.startsAt);
  const ends = w.endsAt === null ? null : Date.parse(w.endsAt);
  if (Number.isNaN(starts) || Number.isNaN(ends)) return s;
  const active = w.hold || (w.enabled && (starts === null || now >= starts) && (ends === null || now < ends));
  if (active === s.active) return s;
  return { ...s, active, endsAt: null };
}

/** Estado de mantenimiento del host en este instante (una sola clave de caché por host; ver {@link load}). */
export async function getMaintenance(host: string): Promise<MaintenanceState> {
  return atInstant(await load(host), Date.now());
}
