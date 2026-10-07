export type AppMode = 'all' | 'public' | 'admin';

/**
 * Destino del enlace «Acceso de plataforma» de la landing, o null si no debe mostrarse.
 * ADMIN_URL válido (https:// o http://localhost) gana; en modo public sin ADMIN_URL se oculta; en el resto, /login.
 */
export function platformAccessHref(mode: AppMode, adminUrl: string): string | null {
  const url = adminUrl.trim();
  if (url.startsWith('https://') || url.startsWith('http://localhost')) return url;
  return mode === 'public' ? null : '/login';
}
