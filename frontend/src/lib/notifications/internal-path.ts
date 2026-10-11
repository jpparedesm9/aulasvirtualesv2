const MAX_LENGTH = 512;
const FORBIDDEN = /[\\\u0000-\u001f\u007f]/;

/** Solo rutas internas (`/algo`): nunca `//host`, esquemas, barras invertidas ni caracteres de control. Defensa en profundidad frente al enlace que guarda el backend. */
export function isInternalPath(link: string | null): link is string {
  return typeof link === 'string' && link.length <= MAX_LENGTH && link.startsWith('/') && !link.startsWith('//') && !FORBIDDEN.test(link);
}
