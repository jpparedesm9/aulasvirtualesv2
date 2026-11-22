import { FONT_STACKS } from './fonts';
import type { ThemeTokens } from './schema';

const kebab = (s: string) => s.replace(/([A-Z])/g, '-$1').toLowerCase();

/**
 * Function: themeToCss
 *
 * Convierte tokens v2 en una única regla `:root{…}` con los nombres de variable del design system.
 * El acento por defecto se llama `--accent`; el resto `--<grupo>-<clave-en-kebab>` (p. ej. `--bg-surface`).
 */
export function themeToCss(t: ThemeTokens): string {
  const vars: string[] = [];
  for (const [group, values] of Object.entries(t.color)) {
    for (const [key, hex] of Object.entries(values)) {
      const name = group === 'accent' && key === 'default' ? 'accent' : `${group}-${kebab(key)}`;
      vars.push(`--${name}:${hex}`);
    }
  }
  vars.push(`--font-sans:${FONT_STACKS[t.font.sans]}`);
  vars.push(`--font-display:${FONT_STACKS[t.font.display]}`);
  vars.push(`--font-serif:${FONT_STACKS[t.font.serif]}`);
  vars.push(`--font-mono:${FONT_STACKS[t.font.mono]}`);
  vars.push(`--font-base-size:${t.font.baseSizePx}px`);
  for (const [k, v] of Object.entries(t.radius)) vars.push(`--radius-${k}:${v}px`);
  vars.push(`--shadow-focus:0 0 0 4px ${t.shadow.focusRing}`);
  vars.push(`--sidebar-width:${t.layout.sidebarWidthPx}px`);
  return `:root{${vars.join(';')}}`;
}

/**
 * Function: buildThemeCss
 *
 * Hoja de estilos completa del tenant: variables del tema + CSS extra (ADR-0016). `</` se escapa por si el CSS acaba incrustado en HTML.
 */
export function buildThemeCss(theme: { tokens: ThemeTokens; customCss: string }): string {
  return themeToCss(theme.tokens) + (theme.customCss ? `\n${theme.customCss.replaceAll('</', '<\\/')}` : '');
}

/**
 * Interface: ThemeHtmlAttributes
 *
 * Atributos `data-*` del elemento raíz que activan esquema, densidad y estilo de navegación en el CSS.
 */
export interface ThemeHtmlAttributes {
  'data-theme': 'light' | 'dark';
  'data-density': 'comfortable' | 'compact';
  'data-nav': 'sidebar' | 'topbar';
}

/**
 * Function: themeAttributes
 *
 * Atributos del elemento raíz a partir de los tokens (`colorScheme`, `layout.density`, `layout.navStyle`).
 */
export function themeAttributes(t: ThemeTokens): ThemeHtmlAttributes {
  return { 'data-theme': t.colorScheme, 'data-density': t.layout.density, 'data-nav': t.layout.navStyle };
}
