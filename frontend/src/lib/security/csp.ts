export interface CspOrigins {
  imgOrigins: string[];
  connectOrigins: string[];
  /** Orígenes que la página puede incrustar en <iframe> (PDF prefirmados de S3) o reproducir en <audio>/<video>. Los reproductores van en MEDIA_FRAME_ORIGINS. */
  frameOrigins?: string[];
}

/** Reproductores y miniaturas de vídeo admitidos (spec de material §9). La fase 2 añade los de Bunny. */
export const MEDIA_FRAME_ORIGINS = ['https://www.youtube-nocookie.com'] as const;
export const MEDIA_IMG_ORIGINS = ['https://i.ytimg.com'] as const;

/** CSP estricta por respuesta: scripts y estilos solo con nonce; imágenes/conexiones solo self + S3 (+ miniaturas de YouTube); marcos solo S3 + YouTube sin cookies. `dev` añade 'unsafe-eval' (Next dev).
 *  `selfFraming` permite que la propia app la incruste (`frame-ancestors 'self'`): solo la vista previa del editor de tema. */
export function buildCsp(nonce: string, origins: CspOrigins, opts: { dev?: boolean; selfFraming?: boolean } = {}): string {
  const clean = (xs: string[]) => xs.filter((x) => x && x.trim().length > 0).map((x) => x.trim());
  const img = ["'self'", 'data:', ...clean(origins.imgOrigins), ...MEDIA_IMG_ORIGINS].join(' ');
  const connect = ["'self'", ...clean(origins.connectOrigins)].join(' ');
  const frame = ["'self'", ...clean(origins.frameOrigins ?? []), ...MEDIA_FRAME_ORIGINS].join(' ');
  const media = ["'self'", ...clean(origins.frameOrigins ?? [])].join(' ');
  return [
    "default-src 'self'",
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'${opts.dev ? " 'unsafe-eval'" : ''}`,
    `style-src 'self' 'nonce-${nonce}'`,
    // Atributos style="…" (React `style={{}}`, p. ej. anchos de ProgressBar): sin esto el HTML renderizado en servidor los pierde.
    "style-src-attr 'unsafe-inline'",
    `img-src ${img}`,
    "font-src 'self'",
    `connect-src ${connect}`,
    `frame-src ${frame}`,
    `media-src ${media}`,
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
