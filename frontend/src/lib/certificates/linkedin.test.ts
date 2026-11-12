import { linkedInUrl } from './linkedin';

describe('linkedInUrl', () => {
  it('arma el enlace de LinkedIn con los parámetros exactos y codificados', () => {
    const url = linkedInUrl({ name: 'Certificado de aprobación: Álgebra & más', organization: 'Instituto «Demo»', issuedOn: '2026-03-09', verificationUrl: 'https://inst.test/verificar/ABCD-1234-EF56', code: 'ABCD-1234-EF56' });
    expect(url).toBe('https://www.linkedin.com/profile/add?startTask=CERTIFICATION_NAME'
      + '&name=Certificado%20de%20aprobaci%C3%B3n%3A%20%C3%81lgebra%20%26%20m%C3%A1s'
      + '&organizationName=Instituto%20%C2%ABDemo%C2%BB&issueYear=2026&issueMonth=3'
      + '&certUrl=https%3A%2F%2Finst.test%2Fverificar%2FABCD-1234-EF56&certId=ABCD-1234-EF56');
  });

  it('toma año y mes del día impreso, sin convertir zonas', () => {
    const url = new URL(linkedInUrl({ name: 'x', organization: 'y', issuedOn: '2026-11-30', verificationUrl: 'https://i.test/v', code: 'C' }));
    expect(url.searchParams.get('issueYear')).toBe('2026');
    expect(url.searchParams.get('issueMonth')).toBe('11');
  });
});
