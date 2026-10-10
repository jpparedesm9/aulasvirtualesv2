import type { MaintenanceView } from '@/lib/api/types';
import { ApiError } from '@/lib/api/problem';
import { unsafeMarkdownLinks } from '@/lib/site/safe-url';

export const MAX_TITLE = 200;
export const MAX_MESSAGE = 2000;

/** Estado editable. Las fechas son el valor de un `<input type="datetime-local">` (hora local, sin zona) o `''`. */
export interface FormState {
  enabled: boolean;
  title: Record<string, string>;
  message: Record<string, string>;
  startsAt: string;
  endsAt: string;
  showEndsAt: boolean;
}

export const codePoints = (s: string): number => { let n = 0; for (const _ of s) n++; return n; };

const pad = (n: number) => String(n).padStart(2, '0');

/** Instante ISO (UTC) → valor `datetime-local` en la zona horaria del navegador; `''` si no hay fecha válida. */
export function toLocalInput(iso: string | null): string {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/**
 * Valor `datetime-local` (hora local) → instante ISO UTC. Un `datetime-local` sin zona se interpreta como hora local.
 * Si el valor no ha cambiado respecto al instante original (que puede traer segundos) se devuelve el original intacto.
 */
export function toInstant(local: string, original: string | null): string | null {
  if (!local) return null;
  if (original && toLocalInput(original) === local) return original;
  const d = new Date(local);
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

export function fromView(v: MaintenanceView): FormState {
  return { enabled: v.enabled, title: { ...v.title }, message: { ...v.message }, startsAt: toLocalInput(v.startsAt), endsAt: toLocalInput(v.endsAt), showEndsAt: v.showEndsAt };
}

const clean = (m: Record<string, string>, locales: readonly string[]) => {
  const out: Record<string, string> = {};
  for (const l of locales) { const t = (m[l] ?? '').trim(); if (t) out[l] = t; }
  return out;
};

/** Cuerpo del PUT: solo idiomas con texto, fechas como instantes ISO o `null`. */
export function toBody(s: FormState, locales: readonly string[], saved: MaintenanceView) {
  return {
    enabled: s.enabled,
    title: clean(s.title, locales),
    message: clean(s.message, locales),
    startsAt: toInstant(s.startsAt, saved.startsAt),
    endsAt: toInstant(s.endsAt, saved.endsAt),
    showEndsAt: s.showEndsAt,
  };
}

export const isDirty = (a: FormState, b: FormState, locales: readonly string[]): boolean =>
  JSON.stringify([a.enabled, clean(a.title, locales), clean(a.message, locales), a.startsAt, a.endsAt, a.showEndsAt])
  !== JSON.stringify([b.enabled, clean(b.title, locales), clean(b.message, locales), b.startsAt, b.endsAt, b.showEndsAt]);

/** Instantes ISO ya guardados: conservan los segundos que `datetime-local` (a precisión de minuto) no muestra. */
export type SavedWindow = { startsAt: string | null; endsAt: string | null };

/**
 * Milisegundos de un valor `datetime-local`; si no cambió respecto al instante guardado, el del instante guardado (con sus segundos).
 * `null` si el campo está vacío; `NaN` si no es una fecha.
 */
function instantMs(local: string, original: string | null | undefined): number | null {
  if (!local) return null;
  return Date.parse(toInstant(local, original ?? null) ?? local);
}

export type ErrorCode = 'titleRequired' | 'messageRequired' | 'titleTooLong' | 'messageTooLong' | 'unsafe' | 'endBeforeStart' | 'invalidDate' | 'unsupportedLocale';
/** Claves: `title.<idioma>`, `message.<idioma>`, `startsAt`, `endsAt`. */
export type Errors = Record<string, ErrorCode>;

/** Espejo de `MaintenanceService.update`. Los «obligatorio» solo se piden al guardar (`required`), para no gritar al activar el interruptor. */
export function validate(s: FormState, defaultLocale: string, locales: readonly string[], required: boolean, saved?: SavedWindow): Errors {
  const e: Errors = {};
  for (const l of locales) {
    const title = (s.title[l] ?? '').trim();
    const message = (s.message[l] ?? '').trim();
    if (codePoints(title) > MAX_TITLE) e[`title.${l}`] = 'titleTooLong';
    if (codePoints(message) > MAX_MESSAGE) e[`message.${l}`] = 'messageTooLong';
    else if (unsafeMarkdownLinks(message).length > 0) e[`message.${l}`] = 'unsafe';
  }
  if (required && s.enabled) {
    if (!(s.title[defaultLocale] ?? '').trim()) e[`title.${defaultLocale}`] = 'titleRequired';
    if (!(s.message[defaultLocale] ?? '').trim()) e[`message.${defaultLocale}`] = 'messageRequired';
  }
  const a = instantMs(s.startsAt, saved?.startsAt);
  const b = instantMs(s.endsAt, saved?.endsAt);
  if (a !== null && Number.isNaN(a)) e['startsAt'] = 'invalidDate';
  if (b !== null && Number.isNaN(b)) e['endsAt'] = 'invalidDate';
  if (a !== null && b !== null && !Number.isNaN(a) && !Number.isNaN(b) && b <= a) e['endsAt'] = 'endBeforeStart';
  return e;
}

export type Status = { kind: 'inactive' | 'active' | 'expired' | 'platform' } | { kind: 'scheduled'; at: Date };

/** Misma regla que el backend: retención de plataforma, o activo y `now ∈ [inicio, fin)` con límites abiertos si faltan. */
export function statusOf(s: FormState, platformHold: boolean, now: number, saved?: SavedWindow): Status {
  if (platformHold) return { kind: 'platform' };
  if (!s.enabled) return { kind: 'inactive' };
  const start = instantMs(s.startsAt, saved?.startsAt) ?? NaN;
  const end = instantMs(s.endsAt, saved?.endsAt) ?? NaN;
  if (!Number.isNaN(end) && now >= end) return { kind: 'expired' };
  if (!Number.isNaN(start) && now < start) return { kind: 'scheduled', at: new Date(start) };
  return { kind: 'active' };
}

const REASONS: [RegExp, ErrorCode | ((field: string) => ErrorCode)][] = [
  [/required/, (f) => (f === 'title' ? 'titleRequired' : 'messageRequired')],
  [/too long/, (f) => (f === 'title' ? 'titleTooLong' : 'messageTooLong')],
  [/unsupported locale/, 'unsupportedLocale'],
  [/unsafe/, 'unsafe'],
  [/must be after/, 'endBeforeStart'],
];

/** `title.es: too long`, `message.en: unsafe link or markup`, `endsAt: must be after startsAt` → errores por campo; `null` si no se reconoce. */
export function mapServerError(e: unknown): Errors | null {
  if (!(e instanceof ApiError) || e.status !== 422) return null;
  const out: Errors = {};
  const texts = [e.message, ...Object.entries(e.fieldErrors).map(([k, v]) => `${k}: ${v}`)];
  for (const text of texts) {
    const m = /^(title|message|startsAt|endsAt)(?:\.([A-Za-z0-9_-]+))?:\s*(.*)$/.exec(text);
    if (!m) continue;
    const [, field, locale, reason] = m as unknown as [string, string, string | undefined, string];
    const hit = REASONS.find(([re]) => re.test(reason));
    if (!hit) continue;
    const code = typeof hit[1] === 'function' ? hit[1](field) : hit[1];
    out[locale ? `${field}.${locale}` : field] = code;
  }
  return Object.keys(out).length ? out : null;
}
