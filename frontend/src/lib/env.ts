import { z } from 'zod';

/**
 * File: env.ts
 *
 * Variables de entorno del servidor validadas con zod. Solo servidor: nunca importar desde componentes cliente. El proxy
 * (<proxy>) no usa este módulo: lee `process.env` directamente (STORAGE_ORIGINS, MEDIA_CDN_ORIGINS, VIDEO_SERVICE_ORIGINS,
 * SCORM_CONTENT_ORIGIN, PAGOPLUX_ORIGINS, APP_MODE, APP_BASE_DOMAIN, COOKIE_SECURE).
 */

/**
 * Constant: shape
 *
 * Esquema de las variables, con sus valores por defecto de desarrollo (API en `http://localhost:8080`, dominio base `localhost`,
 * cookies `Secure`, modo `all`). `API_BASE_URL` pierde las barras finales. `CLIENT_IP_HEADER` elige de qué cabecera se toma la IP
 * del cliente (ver <clientIp>).
 */
const shape = z.object({
  API_BASE_URL: z.url().transform((v) => v.replace(/\/+$/, '')).default('http://localhost:8080'),
  BFF_PROXY_TOKEN: z.string().default(''),
  APP_BASE_DOMAIN: z.string().min(1).default('localhost'),
  CLIENT_IP_HEADER: z.enum(['x-forwarded-for', 'cf-connecting-ip', 'x-real-ip']).default('x-forwarded-for'),
  /** Orígenes del S3 externo (separados por espacios) permitidos en img-src/connect-src de la CSP. */
  STORAGE_ORIGINS: z.string().default(''),
  /** Origen del CDN de Bunny (miniaturas de vídeo) en img-src, separados por espacios; lo muestra el portal en «Vídeo (Bunny Stream)». */
  MEDIA_CDN_ORIGINS: z.string().default(''),
  /** Servicio de vídeo propio (separados por comas o espacios): origen de entrega (frame-src) y endpoint del bucket del PUT (connect-src). El proxy lo lee de process.env. */
  VIDEO_SERVICE_ORIGINS: z.string().default(''),
  /** Origen del Worker de contenido SCORM (la contenedora del reproductor) en frame-src de las páginas de la institución. El proxy lo lee de process.env. */
  SCORM_CONTENT_ORIGIN: z.string().default(''),
  /** Orígenes extra (https, separados por comas o espacios) de la CSP de la página de pago `/pagar`, además de los del Paybox y jQuery
   *  (DEFAULT_PAGOPLUX_ORIGINS en src/lib/pagoplux/origins.ts). Solo esa ruta y solo en una institución. El proxy lo lee de process.env. */
  PAGOPLUX_ORIGINS: z.string().default(''),
  COOKIE_SECURE: z.enum(['true', 'false']).default('true').transform((v) => v === 'true'),
  /** all: dev/Docker (todo en un host) · public: Worker público (sin consola de plataforma) · admin: portal superadmin. */
  APP_MODE: z.enum(['all', 'public', 'admin']).default('all'),
  /** URL absoluta del portal admin (enlace «Acceso de plataforma» de la landing pública). */
  ADMIN_URL: z.string().default(''),
  /** Service token de Cloudflare Access para llamar a la API protegida (solo el Worker admin lo define). */
  CF_ACCESS_CLIENT_ID: z.string().default(''),
  CF_ACCESS_CLIENT_SECRET: z.string().default(''),
});

/**
 * Constant: schema
 *
 * Los valores vacíos (`FOO=`) se tratan como no definidos para que apliquen los defaults.
 */
const schema = z.preprocess(
  (raw) =>
    Object.fromEntries(Object.entries((raw ?? {}) as Record<string, unknown>).filter(([, v]) => v !== '')),
  shape,
);

/**
 * Type: Env
 *
 * Variables de servidor ya validadas y con valores por defecto aplicados.
 */
export type Env = z.infer<typeof shape>;

let cached: Env | null = null;
/**
 * Function: env
 *
 * Variables de servidor validadas una vez por proceso (se cachean tras el primer `parse`). Nunca importar desde componentes cliente.
 *
 * Returns:
 *
 *    El objeto <Env>. Lanza `ZodError` si alguna variable es inválida (p. ej. `API_BASE_URL` no es URL).
 */
export function env(): Env {
  if (!cached) cached = schema.parse(process.env);
  return cached;
}

/**
 * Function: __resetEnvForTests
 *
 * Solo para tests: descarta la caché por proceso.
 */
export function __resetEnvForTests(): void {
  cached = null;
}
