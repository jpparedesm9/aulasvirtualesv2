import { z } from 'zod';

/**
 * File: env.ts
 *
 * Server environment variables validated with zod. Server only: never import from client components. The proxy
 * (<proxy>) does not use this module: it reads `process.env` directly (STORAGE_ORIGINS, MEDIA_CDN_ORIGINS, VIDEO_SERVICE_ORIGINS,
 * SCORM_CONTENT_ORIGIN, PAGOPLUX_ORIGINS, APP_MODE, APP_BASE_DOMAIN, COOKIE_SECURE).
 */

/**
 * Constant: shape
 *
 * Schema of the variables, with their development defaults (API at `http://localhost:8080`, base domain `localhost`,
 * `Secure` cookies, mode `all`). `API_BASE_URL` loses its trailing slashes. `CLIENT_IP_HEADER` chooses which header the client IP
 * is taken from (see <clientIp>).
 */
const shape = z.object({
  API_BASE_URL: z.url().transform((v) => v.replace(/\/+$/, '')).default('http://localhost:8080'),
  BFF_PROXY_TOKEN: z.string().default(''),
  APP_BASE_DOMAIN: z.string().min(1).default('localhost'),
  CLIENT_IP_HEADER: z.enum(['x-forwarded-for', 'cf-connecting-ip', 'x-real-ip']).default('x-forwarded-for'),
  /** Origins of the external S3 (space-separated) allowed in img-src/connect-src of the CSP. */
  STORAGE_ORIGINS: z.string().default(''),
  /** Origin of the Bunny CDN (video thumbnails) in img-src, space-separated; the portal shows it in «Vídeo (Bunny Stream)». */
  MEDIA_CDN_ORIGINS: z.string().default(''),
  /** Own video service (comma- or space-separated): delivery origin (frame-src) and bucket endpoint of the PUT (connect-src). The proxy reads it from process.env. */
  VIDEO_SERVICE_ORIGINS: z.string().default(''),
  /** Origin of the SCORM content Worker (the player's container) in frame-src of the institution pages. The proxy reads it from process.env. */
  SCORM_CONTENT_ORIGIN: z.string().default(''),
  /** Extra origins (https, comma- or space-separated) for the CSP of the `/pagar` payment page, in addition to those of the Paybox and jQuery
   *  (DEFAULT_PAGOPLUX_ORIGINS in src/lib/pagoplux/origins.ts). Only that route and only in an institution. The proxy reads it from process.env. */
  PAGOPLUX_ORIGINS: z.string().default(''),
  COOKIE_SECURE: z.enum(['true', 'false']).default('true').transform((v) => v === 'true'),
  /** Custom URL scheme of the mobile app, the only non-web address the central SSO return follows. Must match the backend's `app-return-scheme`.
   *  Never `http` or `https`: every web return would be taken for the app's. */
  SSO_APP_RETURN_SCHEME: z.string().regex(/^[a-z][a-z0-9+.-]*$/).refine((v) => v !== 'http' && v !== 'https').default('aulasvirtuales'),
  /** all: dev/Docker (everything on one host) · public: public Worker (no platform console) · admin: superadmin portal. */
  APP_MODE: z.enum(['all', 'public', 'admin']).default('all'),
  /** Absolute URL of the admin portal («Acceso de plataforma» link of the public landing). */
  ADMIN_URL: z.string().default(''),
  /** Cloudflare Access service token to call the protected API (only the admin Worker defines it). */
  CF_ACCESS_CLIENT_ID: z.string().default(''),
  CF_ACCESS_CLIENT_SECRET: z.string().default(''),
});

/**
 * Constant: schema
 *
 * Empty values (`FOO=`) are treated as undefined so the defaults apply.
 */
const schema = z.preprocess(
  (raw) =>
    Object.fromEntries(Object.entries((raw ?? {}) as Record<string, unknown>).filter(([, v]) => v !== '')),
  shape,
);

/**
 * Type: Env
 *
 * Server variables already validated, with defaults applied.
 */
export type Env = z.infer<typeof shape>;

let cached: Env | null = null;
/**
 * Function: env
 *
 * Server variables validated once per process (cached after the first `parse`). Never import from client components.
 *
 * Returns:
 *
 *    The <Env> object. Throws `ZodError` if any variable is invalid (e.g. `API_BASE_URL` is not a URL).
 */
export function env(): Env {
  if (!cached) cached = schema.parse(process.env);
  return cached;
}

/**
 * Function: __resetEnvForTests
 *
 * For tests only: discards the per-process cache.
 */
export function __resetEnvForTests(): void {
  cached = null;
}
