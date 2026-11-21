import { randomBytes } from 'node:crypto';
import { request } from '@playwright/test';
import { apiBaseUrl, frontendPort } from './fixtures';

/**
 * Calienta el servidor de desarrollo (Turbopack compila cada ruta en su primera visita y puede recargar durante axe: los primeros tests
 * fallaban «en frío»). Registra una institución desechable, entra por el BFF y visita las pantallas principales. Es de mejor esfuerzo: si
 * algo falla no se interrumpe la suite (con `next start` ya compilado no hace falta, y tarda poco).
 */
export default async function globalSetup() {
  const base = `http://localhost:${frontendPort}`;
  const slug = `warm-${Date.now().toString(36)}${randomBytes(2).toString('hex')}`;
  const host = `${slug}.localhost:${frontendPort}`;
  const ctx = await request.newContext({ baseURL: base });
  try {
    await ctx.get('/', { timeout: 120_000 });
    await ctx.get('/register', { timeout: 120_000 });
    const reg = await ctx.post(`${apiBaseUrl}/api/public/registrations`, {
      headers: { Host: new URL(apiBaseUrl).host },
      data: { institutionName: 'Calentamiento', slug, adminEmail: `admin@${slug}.test`, adminPassword: 'AdminClave123!', adminDisplayName: 'Admin', locale: 'es' },
    });
    if (reg.status() !== 201) return;
    await ctx.get('/login', { headers: { Host: host }, timeout: 120_000 });
    await ctx.post('/bff/auth/login', { headers: { Host: host }, data: { login: `admin@${slug}.test`, password: 'AdminClave123!' } });
    for (const path of ['/', '/courses', '/admin/users', '/admin/settings', '/admin/theme', '/admin/categories', '/admin/cohorts', '/admin/domains', '/admin/backups', '/admin/roles']) {
      await ctx.get(path, { headers: { Host: host }, timeout: 120_000 });
    }
  } catch {
    /* calentamiento de mejor esfuerzo */
  } finally {
    await ctx.dispose();
  }
}
