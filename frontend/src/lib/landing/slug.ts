/** Mismo patrón que el asistente de registro: 1 a 63 caracteres, sin guiones en los extremos. */
export const SLUG_RE = /^[a-z0-9](?:[a-z0-9-]{1,61}[a-z0-9])?$/;

/** «Unidad Educativa Santa Lucía» → «unidad-educativa-santa-lucia». Vacío si no queda ningún carácter válido. */
export function slugify(name: string): string {
  return name
    .toLowerCase()
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 63)
    .replace(/-+$/g, '');
}

/** Iniciales (máx. 2) de las palabras de más de 2 letras, para el monograma de una institución. */
export function initials(name: string): string {
  const words = name.trim().split(/\s+/).filter((w) => w.length > 2);
  const out = words.slice(0, 2).map((w) => w.charAt(0).toUpperCase()).join('');
  return out || (name.trim().charAt(0).toUpperCase() || 'A');
}

/** Lo que escribe quien busca su aula: «colegio-x» o «colegio-x.aulasvirtuales.cloud» → slug válido, o null. Nunca una URL libre. */
export function parseInstitutionInput(raw: string, baseDomain: string): string | null {
  let v = raw.trim().toLowerCase().replace(/^https?:\/\//, '').replace(/[/?#].*$/, '');
  const suffix = `.${baseDomain.toLowerCase()}`;
  if (v.endsWith(suffix)) v = v.slice(0, -suffix.length);
  return SLUG_RE.test(v) ? v : null;
}

/** Entrada al aula de una institución: https en producción; http con el puerto actual cuando el dominio base es localhost. */
export function institutionUrl(slug: string, baseDomain: string, current: { port: string }): string {
  const local = baseDomain.toLowerCase() === 'localhost';
  const port = local && current.port ? `:${current.port}` : '';
  return `${local ? 'http' : 'https'}://${slug}.${baseDomain}${port}/login`;
}
