/**
 * Interface: LinkedInCertification
 *
 * Datos de una certificación para rellenar el formulario «Añadir a LinkedIn».
 */
export interface LinkedInCertification {
  /** Nombre de la certificación: tipo y curso. */
  name: string;
  /** Institución que la emitió. */
  organization: string;
  /** Día impreso en el certificado (`yyyy-MM-dd`, el del servidor): de él salen el año y el mes. */
  issuedOn: string;
  verificationUrl: string;
  code: string;
}

/**
 * Function: linkedInUrl
 *
 * Enlace de «Añadir a LinkedIn» (perfil → licencias y certificaciones) con la certificación ya rellenada.
 */
export function linkedInUrl({ name, organization, issuedOn, verificationUrl, code }: LinkedInCertification): string {
  const [year, month] = issuedOn.split('-');
  const params: [string, string][] = [
    ['startTask', 'CERTIFICATION_NAME'], ['name', name], ['organizationName', organization],
    ['issueYear', String(Number(year))], ['issueMonth', String(Number(month))],
    ['certUrl', verificationUrl], ['certId', code],
  ];
  // `URLSearchParams` codificaría los espacios como «+»; LinkedIn espera %20.
  return `https://www.linkedin.com/profile/add?${params.map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&')}`;
}
