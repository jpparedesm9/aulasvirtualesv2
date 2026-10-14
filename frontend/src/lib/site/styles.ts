// Estilo de portada: cada tema del catálogo da a la misma portada (los mismos bloques) una composición propia —héroe, arte de relleno,
// forma de las imágenes y ritmo de las secciones—. Un tema desconocido usa el del tema de referencia.

export const SITE_STYLES = ['aulas', 'aurora', 'campus', 'slate', 'sunset'] as const;
export type SiteStyle = (typeof SITE_STYLES)[number];

export function siteStyleFor(code?: string | null): SiteStyle {
  return (SITE_STYLES as readonly string[]).includes(code ?? '') ? (code as SiteStyle) : 'aulas';
}
