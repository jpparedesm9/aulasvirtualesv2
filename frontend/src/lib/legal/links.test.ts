import { mainDomainUrl, LEGAL_PATHS } from './links';

describe('mainDomainUrl', () => {
  it('apunta al dominio principal con https', () => {
    expect(mainDomainUrl('aulasvirtuales.cloud', LEGAL_PATHS.privacy)).toBe('https://aulasvirtuales.cloud/privacidad');
    expect(mainDomainUrl('aulasvirtuales.cloud', LEGAL_PATHS.terms)).toBe('https://aulasvirtuales.cloud/terminos');
  });
  it('en desarrollo local usa http://localhost:3000', () => {
    expect(mainDomainUrl('localhost', '/privacidad')).toBe('http://localhost:3000/privacidad');
  });
});
