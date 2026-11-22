/**
 * Interface: LinkedInCertification
 *
 * Data of a certification to fill in the «Añadir a LinkedIn» form.
 */
export interface LinkedInCertification {
  /** Name of the certification: type and course. */
  name: string;
  /** Institution that issued it. */
  organization: string;
  /** Day printed on the certificate (`yyyy-MM-dd`, the server's): the year and month come from it. */
  issuedOn: string;
  verificationUrl: string;
  code: string;
}

/**
 * Function: linkedInUrl
 *
 * «Añadir a LinkedIn» link (profile → licenses and certifications) with the certification already filled in.
 */
export function linkedInUrl({ name, organization, issuedOn, verificationUrl, code }: LinkedInCertification): string {
  const [year, month] = issuedOn.split('-');
  const params: [string, string][] = [
    ['startTask', 'CERTIFICATION_NAME'], ['name', name], ['organizationName', organization],
    ['issueYear', String(Number(year))], ['issueMonth', String(Number(month))],
    ['certUrl', verificationUrl], ['certId', code],
  ];
  // `URLSearchParams` would encode spaces as «+»; LinkedIn expects %20.
  return `https://www.linkedin.com/profile/add?${params.map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join('&')}`;
}
