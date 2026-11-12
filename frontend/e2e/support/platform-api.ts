import { apiBaseUrl as API } from '../fixtures';

/** Llamada a la API de plataforma como superadministrador (E2E_PLATFORM_*; el host localhost del backend de desarrollo es la plataforma). */
export async function platform<T = unknown>(method: string, path: string, body?: unknown): Promise<T> {
  const auth = await fetch(`${API}/api/auth/login`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ login: process.env.E2E_PLATFORM_EMAIL, password: process.env.E2E_PLATFORM_PASSWORD }) });
  if (!auth.ok) throw new Error(`login de plataforma → ${auth.status}`);
  const { accessToken } = (await auth.json()) as { accessToken: string };
  const res = await fetch(`${API}${path}`, { method, headers: { 'content-type': 'application/json', authorization: `Bearer ${accessToken}` }, body: body ? JSON.stringify(body) : undefined });
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${await res.text()}`);
  const text = await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

/** Guarda las credenciales de prueba de Google y Microsoft (`OIDC_APPS`); las dos apps quedan «configuradas» en la plataforma. */
export async function configureSsoApps(apps: { google: { clientId: string; clientSecret: string }; microsoft: { clientId: string; clientSecret: string } }): Promise<void> {
  await platform('PUT', '/api/platform/settings/sso', { google: apps.google, microsoft: { ...apps.microsoft, secretExpiresAt: '2030-01-31' } });
}

/** Deja la plataforma sin proveedores configurados (id en blanco = sin configurar; los botones desaparecen en todas las instituciones). */
export async function clearSsoApps(): Promise<void> {
  await platform('PUT', '/api/platform/settings/sso', { google: { clientId: '' }, microsoft: { clientId: '', secretExpiresAt: '' } });
}
