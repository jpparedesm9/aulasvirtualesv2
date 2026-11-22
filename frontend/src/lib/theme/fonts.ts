/**
 * Constant: ALLOWED_FONTS
 *
 * Fonts a theme can choose.
 */
export const ALLOWED_FONTS = ['Geist', 'Geist Mono', 'Fraunces', 'Inter', 'Source Sans 3', 'Merriweather', 'IBM Plex Sans', 'Nunito', 'system-ui'] as const;
/**
 * Type: ThemeFont
 *
 * One of <ALLOWED_FONTS>.
 */
export type ThemeFont = (typeof ALLOWED_FONTS)[number];

/**
 * Constant: FONT_STACKS
 *
 * CSS stack per allowed font. Each one references the variable that next/font exposes on <html> (Task 9 loads the non-brand ones).
 */
export const FONT_STACKS: Record<ThemeFont, string> = {
  Geist: "var(--font-geist),'Geist',ui-sans-serif,system-ui,sans-serif",
  'Geist Mono': "var(--font-geist-mono),'Geist Mono',ui-monospace,Menlo,monospace",
  Fraunces: "var(--font-fraunces),'Fraunces',Georgia,serif",
  Inter: "var(--font-inter),'Inter',ui-sans-serif,system-ui,sans-serif",
  'Source Sans 3': "var(--font-source-sans),'Source Sans 3',ui-sans-serif,system-ui,sans-serif",
  Merriweather: "var(--font-merriweather),'Merriweather',Georgia,serif",
  'IBM Plex Sans': "var(--font-ibm-plex-sans),'IBM Plex Sans',ui-sans-serif,system-ui,sans-serif",
  Nunito: "var(--font-nunito),'Nunito',ui-sans-serif,system-ui,sans-serif",
  'system-ui': 'ui-sans-serif,system-ui,-apple-system,sans-serif',
};
