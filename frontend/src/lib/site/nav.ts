import { localized, type SiteBlock, type SiteContent } from './types';

export type NavKey = 'programs' | 'courses' | 'about' | 'testimonials' | 'faq' | 'contact';
export type HomeNavItem = { href: string; label: string };

const MAX_ITEMS = 5;
const MAX_LABEL = 24;

/** Clave de menú de los bloques que merecen un enlace en la cabecera (en el orden de la portada); el resto no aparece. */
function navKey(block: SiteBlock): NavKey | null {
  switch (block.type) {
    case 'programs': return 'programs';
    case 'featuredCourses': return 'courses';
    case 'split': return 'about';
    case 'testimonials': return 'testimonials';
    case 'faq': return 'faq';
    case 'footer': return 'contact';
    default: return null;
  }
}

/**
 * Menú de la cabecera pública: un enlace a la sección de cada bloque con nombre propio, una vez por tipo y como mucho cinco. Programas
 * usa su título si es corto; los demás, la etiqueta fija (el título de un «texto con imagen» es una frase, no un nombre de menú).
 */
export function homeNav(content: SiteContent, locale: string, defaultLocale: string, label: (key: NavKey) => string, anchor: (b: SiteBlock) => string): HomeNavItem[] {
  const seen = new Set<NavKey>();
  const out: HomeNavItem[] = [];
  for (const block of content.blocks) {
    if (block.hidden) continue;
    const key = navKey(block);
    if (!key || seen.has(key)) continue;
    seen.add(key);
    const own = block.type === 'programs' ? localized(block.props.title, locale, defaultLocale).trim() : '';
    out.push({ href: `#${anchor(block)}`, label: own && own.length <= MAX_LABEL ? own : label(key) });
    if (out.length === MAX_ITEMS) break;
  }
  return out;
}
