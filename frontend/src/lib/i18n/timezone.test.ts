import { isValidZone } from './timezone';

describe('isValidZone', () => {
  it('acepta una zona IANA que entiende Intl', () => {
    expect(isValidZone('America/Guayaquil')).toBe(true);
  });
  it('rechaza una zona desconocida', () => {
    expect(isValidZone('Marte/Olympus')).toBe(false);
  });
  it('rechaza la cadena vacía', () => {
    expect(isValidZone('')).toBe(false);
  });
});
