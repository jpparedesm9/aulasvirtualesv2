import { themeToCss } from '@/lib/theme/css';
import type { ResolvedTheme } from '@/lib/tenant/types';

/** Única etiqueta <style> con nonce: variables del tema + CSS extra del tenant (ADR-0016). */
export function ThemeStyle({ theme, nonce }: { theme: ResolvedTheme; nonce: string }) {
  const css = themeToCss(theme.tokens) + (theme.customCss ? `\n${theme.customCss.replaceAll('</', '<\\/')}` : '');
  return <style nonce={nonce} dangerouslySetInnerHTML={{ __html: css }} />;
}
