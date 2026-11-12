export const LEGAL_PATHS = { privacy: '/privacidad', terms: '/terminos' } as const;

/**
 * URL absoluta de una página pública del dominio principal (las instituciones no las sirven, así que su pantalla de entrada enlaza fuera).
 * `localhost` es el desarrollo local (http, puerto 3000); cualquier otro dominio base es https.
 */
export function mainDomainUrl(baseDomain: string, path: string): string {
  const origin = baseDomain === 'localhost' ? 'http://localhost:3000' : `https://${baseDomain}`;
  return `${origin}${path}`;
}
