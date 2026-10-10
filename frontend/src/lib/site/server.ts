import 'server-only';
import { SUPPORTED_LOCALES } from '@/lib/i18n/locale';
import { fetchBackend } from '@/lib/tenant/server';
import { createSiteContentSchema } from './schema';
import type { SiteContent, SiteHomeResponse } from './types';

const LOCALE_LIKE = /^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$/;

/** Profundidad máxima que recorre `keysOf`: un documento válido nunca pasa de ~6 niveles; más allá no se buscan claves (sin lanzar). */
const MAX_KEY_DEPTH = 32;

function keysOf(value: unknown, out: Set<string>, depth = 0): Set<string> {
  if (depth > MAX_KEY_DEPTH) return out;
  if (Array.isArray(value)) value.forEach((v) => keysOf(v, out, depth + 1));
  else if (value && typeof value === 'object') {
    for (const [k, v] of Object.entries(value)) {
      if (LOCALE_LIKE.test(k)) out.add(k);
      keysOf(v, out, depth + 1);
    }
  }
  return out;
}

/** Los únicos avisos del esquema que cambian según el idioma por defecto elegido. */
const isLocaleIssue = (issue: unknown): boolean => /default locale/.test((issue as { message?: string } | null)?.message ?? '');

/**
 * Validación de LECTURA: solo seguridad (URLs, marcado, límites, estructura). La pertenencia de idiomas la comprobó el backend al publicar y
 * la institución pudo cambiar después sus idiomas, así que aquí se aceptan los de la app, los del tenant y los que traiga el documento, y el
 * idioma por defecto es el del tenant si el documento lo cubre o, si no, el primero que lo cubra (el renderizador ya cae de un idioma a otro).
 */
function validateForRead(content: unknown, tenant: { defaultLocale: string; supportedLocales: readonly string[] }): SiteContent | { issues: unknown } {
  const candidates = [...new Set([tenant.defaultLocale, ...tenant.supportedLocales, ...SUPPORTED_LOCALES, ...keysOf(content, new Set())])];
  let firstIssues: unknown = null;
  for (const defaultLocale of candidates) {
    const parsed = createSiteContentSchema({ defaultLocale, locales: candidates }).safeParse(content);
    if (parsed.success) return parsed.data as SiteContent;
    firstIssues ??= parsed.error.issues;
    // Si ningún aviso depende del idioma por defecto, otro candidato fallaría igual: no se vuelve a analizar el documento.
    if (!parsed.error.issues.some(isLocaleIssue)) break;
  }
  return { issues: firstIssues };
}

/**
 * Portada publicada del host (o `content: null`). Caché 60 s por host, invalidable con la etiqueta `site:<host>`.
 * El documento se valida (ver validateForRead): si no pasa se registra y se trata como «sin portada», de modo que
 * un documento defectuoso nunca rompe `/`. Un fallo del backend lanza (como getTenant).
 */
export async function getSiteHome(host: string, tenant: { defaultLocale: string; supportedLocales: readonly string[] }): Promise<SiteHomeResponse> {
  const res = await fetchBackend('/api/public/site/home', { host, next: { revalidate: 60, tags: [`site:${host}`] } });
  if (!res.ok) throw new Error(`site home lookup failed: ${res.status}`);
  const body = (await res.json()) as SiteHomeResponse;
  if (body.content == null) return { ...body, content: null };
  const result = validateForRead(body.content, tenant);
  if ('schemaVersion' in result) return { ...body, content: result };
  console.error('[site] invalid home content for host', host, result.issues);
  return { ...body, content: null };
}
