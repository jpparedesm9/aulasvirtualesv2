import { normalizeCode, publicPdfHref, verifyHref } from './code';

describe('normalizeCode', () => {
  it('recorta, pasa a mayúsculas y da formato XXXX-XXXX-XXXX', () => {
    expect(normalizeCode('  abcd-1234-ef56 ')).toBe('ABCD-1234-EF56');
  });
  it('acepta el código sin guiones o con espacios', () => {
    expect(normalizeCode('abcd1234ef56')).toBe('ABCD-1234-EF56');
    expect(normalizeCode('abcd 1234 ef56')).toBe('ABCD-1234-EF56');
  });
  it('cambia las letras que se confunden como el servidor (O→0, I y L→1)', () => {
    expect(normalizeCode('ABCD-I2O4-EF5L')).toBe('ABCD-1204-EF51');
  });
  it('devuelve null si no puede ser un código', () => {
    expect(normalizeCode('')).toBeNull();
    expect(normalizeCode('ABCD-1234')).toBeNull();
    expect(normalizeCode('ABCD-1234-EF56-7')).toBeNull();
    expect(normalizeCode('ABCD-1234-EF5U')).toBeNull();
  });
});

describe('enlaces', () => {
  it('codifican el código', () => {
    expect(verifyHref('A B')).toBe('/verificar/A%20B');
    expect(publicPdfHref('ABCD-1234-EF56')).toBe('/api/public/certificates/ABCD-1234-EF56/pdf');
  });
});
