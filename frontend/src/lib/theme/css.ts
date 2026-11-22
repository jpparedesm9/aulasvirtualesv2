import { FONT_STACKS } from './fonts';
import type { ThemeTokens } from './schema';

const kebab = (s: string) => s.replace(/([A-Z])/g, '-$1').toLowerCase();

/**
 * Function: themeToCss
 *
 * Converts v2 tokens into a single `:root{…}` rule with the design system's variable names.
 * The default accent is called `--accent`; the rest are `--<group>-<key-in-kebab>` (e.g. `--bg-surface`).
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
 * Complete stylesheet of the tenant: theme variables + extra CSS (ADR-0016). `</` is escaped in case the CSS ends up embedded in HTML.
 */
export function buildThemeCss(theme: { tokens: ThemeTokens; customCss: string }): string {
  return themeToCss(theme.tokens) + (theme.customCss ? `\n${theme.customCss.replaceAll('</', '<\\/')}` : '');
}

/**
 * Interface: ThemeHtmlAttributes
 *
 * `data-*` attributes of the root element that activate scheme, density and navigation style in the CSS.
 */
export interface ThemeHtmlAttributes {
  'data-theme': 'light' | 'dark';
  'data-density': 'comfortable' | 'compact';
  'data-nav': 'sidebar' | 'topbar';
}

/**
 * Function: themeAttributes
 *
 * Attributes of the root element from the tokens (`colorScheme`, `layout.density`, `layout.navStyle`).
 */
export function themeAttributes(t: ThemeTokens): ThemeHtmlAttributes {
  return { 'data-theme': t.colorScheme, 'data-density': t.layout.density, 'data-nav': t.layout.navStyle };
}
