import { z } from 'zod';
import { ALLOWED_FONTS } from './fonts';

const hex = z.string().regex(/^#[0-9a-fA-F]{6}$/, 'color hex #RRGGBB');
const int = (min: number, max: number) => z.number().int().min(min).max(max);
const group = <K extends string>(keys: readonly K[]) =>
  z.object(Object.fromEntries(keys.map((k) => [k, hex])) as Record<K, typeof hex>).strict();

export const COLOR_GROUPS = {
  bg: ['app', 'surface', 'sunken', 'elevated', 'sidebar', 'inverse'],
  fg: ['primary', 'default', 'muted', 'subtle', 'disabled', 'onBrand', 'onStrong', 'link', 'linkHover'],
  border: ['subtle', 'default', 'strong', 'focus'],
  fill: ['subtle', 'subtleHover', 'strong', 'strongHover'],
  accent: ['default', 'hover', 'soft', 'softHover'],
  status: ['success', 'successSoft', 'info', 'infoSoft', 'warning', 'warningSoft', 'danger', 'dangerSoft', 'xp', 'xpSoft'],
} as const;

const font = z.enum(ALLOWED_FONTS);

export const themeTokensSchema = z.object({
  color: z.object({
    bg: group(COLOR_GROUPS.bg),
    fg: group(COLOR_GROUPS.fg),
    border: group(COLOR_GROUPS.border),
    fill: group(COLOR_GROUPS.fill),
    accent: group(COLOR_GROUPS.accent),
    status: group(COLOR_GROUPS.status),
  }).strict(),
  font: z.object({ sans: font, display: font, serif: font, mono: font, baseSizePx: int(12, 20) }).strict(),
  radius: z.object({ sm: int(0, 32), md: int(0, 32), lg: int(0, 32), xl: int(0, 32), '2xl': int(0, 32) }).strict(),
  shadow: z.object({ focusRing: z.string().regex(/^rgba\(\d{1,3},\d{1,3},\d{1,3},(0|0?\.\d{1,3}|1)\)$/) }).strict(),
  layout: z.object({ navStyle: z.enum(['sidebar', 'topbar']), density: z.enum(['comfortable', 'compact']), sidebarWidthPx: int(200, 320) }).strict(),
  colorScheme: z.enum(['light', 'dark']),
}).strict();

export type ThemeTokens = z.infer<typeof themeTokensSchema>;

/** Overrides: subconjunto anidado del esquema. */
export const partialThemeTokensSchema = z.object({
  color: z.object({
    bg: group(COLOR_GROUPS.bg).partial(),
    fg: group(COLOR_GROUPS.fg).partial(),
    border: group(COLOR_GROUPS.border).partial(),
    fill: group(COLOR_GROUPS.fill).partial(),
    accent: group(COLOR_GROUPS.accent).partial(),
    status: group(COLOR_GROUPS.status).partial(),
  }).strict().partial(),
  font: themeTokensSchema.shape.font.partial(),
  radius: themeTokensSchema.shape.radius.partial(),
  shadow: themeTokensSchema.shape.shadow.partial(),
  layout: themeTokensSchema.shape.layout.partial(),
  colorScheme: themeTokensSchema.shape.colorScheme,
}).strict().partial();

export type ThemeOverrides = z.infer<typeof partialThemeTokensSchema>;

const FORBIDDEN_KEYS = new Set(['__proto__', 'constructor', 'prototype']);

/**
 * Fusión base ← overrides. Los objetos anidados se fusionan clave a clave, los escalares se reemplazan
 * y las claves `undefined` se ignoran. `overrides` se valida primero con `partialThemeTokensSchema`
 * (estricto: rechaza claves desconocidas, incluida `__proto__`) y el resultado se vuelve a validar
 * con `themeTokensSchema`; lanza `ZodError` si alguna de las dos validaciones falla (p. ej. `null`).
 * No muta `base`.
 */
export function mergeTokens(base: ThemeTokens, overrides: ThemeOverrides): ThemeTokens {
  const safe = partialThemeTokensSchema.parse(overrides);
  const out: Record<string, unknown> = structuredClone(base);
  const walk = (target: Record<string, unknown>, src: Record<string, unknown>) => {
    for (const [k, v] of Object.entries(src)) {
      if (v === undefined || FORBIDDEN_KEYS.has(k)) continue;
      if (v && typeof v === 'object' && !Array.isArray(v) && typeof target[k] === 'object' && target[k] !== null) {
        walk(target[k] as Record<string, unknown>, v as Record<string, unknown>);
      } else {
        target[k] = v;
      }
    }
  };
  walk(out, safe as Record<string, unknown>);
  return themeTokensSchema.parse(out);
}
