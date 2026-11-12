export interface LinkedInCertification {
  /** Nombre de la certificación: tipo y curso. */
  name: string;
  /** Institución que la emitió. */
  organization: string;
  /** Instante de emisión; el año y el mes se toman en UTC, como los guarda el servidor. */
  issuedAt: string;
  verificationUrl: string;
  code: string;
}

/** Enlace de «Añadir a LinkedIn» (perfil → licencias y certificaciones) con la certificación ya rellenada. */
export function linkedInUrl({ name, organization, issuedAt, verificationUrl, code }: LinkedInCertification): string {
  const issued = new Date(issuedAt);
  const params: [string, string][] = [
    ['startTask', 'CERTIFICATION_NAME'], ['name', name], ['organizationName', organization],
    ['issueYear', String(issued.getUTCFullYear())], ['issueMonth', String(issued.getUTCMonth() + 1)],
    ['certUrl', verificationUrl], ['certId', code],
  ];
  // `URLSearchParams` codificaría los espacios como «+»; LinkedIn espera %20.
  return `https://www.linkedin.com/profile/add?${params.map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&')}`;
}
