import { z } from 'zod';

const schema = z.object({
  API_BASE_URL: z.url().default('http://localhost:8080'),
  BFF_PROXY_TOKEN: z.string().default(''),
  APP_BASE_DOMAIN: z.string().min(1).default('localhost'),
  CLIENT_IP_HEADER: z.enum(['x-forwarded-for', 'cf-connecting-ip', 'x-real-ip']).default('x-forwarded-for'),
  COOKIE_SECURE: z.enum(['true', 'false']).default('true').transform((v) => v === 'true'),
});

export type Env = z.infer<typeof schema>;

let cached: Env | null = null;
/** Variables de servidor validadas una vez por proceso. Nunca importar desde componentes cliente. */
export function env(): Env {
  if (!cached) cached = schema.parse(process.env);
  return cached;
}
