export interface CspOrigins {
  imgOrigins: string[];
  connectOrigins: string[];
}

/** CSP estricta por respuesta: scripts y estilos solo con nonce; imágenes/conexiones solo self + S3. `dev` añade 'unsafe-eval' (Next dev).
 *  `selfFraming` permite que la propia app la incruste (`frame-ancestors 'self'`): solo la vista previa del editor de tema. */
export function buildCsp(nonce: string, origins: CspOrigins, opts: { dev?: boolean; selfFraming?: boolean } = {}): string {
  const clean = (xs: string[]) => xs.filter((x) => x && x.trim().length > 0).map((x) => x.trim());
  const img = ["'self'", 'data:', ...clean(origins.imgOrigins)].join(' ');
  const connect = ["'self'", ...clean(origins.connectOrigins)].join(' ');
  return [
    "default-src 'self'",
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'${opts.dev ? " 'unsafe-eval'" : ''}`,
    `style-src 'self' 'nonce-${nonce}'`,
    // Atributos style="…" (React `style={{}}`, p. ej. anchos de ProgressBar): sin esto el HTML renderizado en servidor los pierde.
    "style-src-attr 'unsafe-inline'",
    `img-src ${img}`,
    "font-src 'self'",
    `connect-src ${connect}`,
    "frame-src 'self'",
    `frame-ancestors ${opts.selfFraming ? "'self'" : "'none'"}`,
    "base-uri 'self'",
    "form-action 'self'",
    "object-src 'none'",
  ].join('; ') + ';';
}

export function randomNonce(): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return btoa(String.fromCharCode(...bytes));
}

/** Origen (scheme://host[:port]) de una URL, o '' si no parsea. */
export function originOf(url: string | undefined | null): string {
  if (!url) return '';
  try { return new URL(url).origin; } catch { return ''; }
}
