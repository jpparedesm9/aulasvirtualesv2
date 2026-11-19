import { isValidEcuadorId, normalizeEcuadorId } from './ecuador-id';

/** Los mismos casos que EcuadorIdTest del backend: el algoritmo debe coincidir (el servidor vuelve a validar). */
describe('isValidEcuadorId', () => {
  it('accepts a valid cédula and the RUC of a natural person', () => {
    expect(isValidEcuadorId('1710034065')).toBe(true);
    expect(isValidEcuadorId('1710034065001')).toBe(true);
  });

  it('rejects a wrong check digit', () => {
    expect(isValidEcuadorId('1710034066')).toBe(false);
    expect(isValidEcuadorId('1710034066001')).toBe(false);
  });

  it('checks the province (01–24 or 30)', () => {
    expect(isValidEcuadorId('9910034065')).toBe(false);
    expect(isValidEcuadorId('2400000002')).toBe(true);
    expect(isValidEcuadorId('3000000004')).toBe(true);
    // dígito verificador correcto, provincia 25 inexistente
    expect(isValidEcuadorId('2500000001')).toBe(false);
    expect(isValidEcuadorId('0000000000')).toBe(false);
  });

  it('requires the third digit below 6 (natural persons)', () => {
    expect(isValidEcuadorId('1760000008')).toBe(false);
  });

  it('only accepts 10 digits or 13 ending in 001', () => {
    expect(isValidEcuadorId('1710034065002')).toBe(false);
    expect(isValidEcuadorId('171003406')).toBe(false);
    expect(isValidEcuadorId('17100340650')).toBe(false);
    expect(isValidEcuadorId('17100340a5')).toBe(false);
    expect(isValidEcuadorId('')).toBe(false);
    expect(isValidEcuadorId('１７１００３４０６５')).toBe(false);
  });

  it('ignores spaces and dashes like the backend normalization', () => {
    expect(normalizeEcuadorId(' 171003406-5 ')).toBe('1710034065');
    expect(isValidEcuadorId(' 171003406-5 ')).toBe(true);
    expect(isValidEcuadorId('1710034065 001')).toBe(true);
  });
});
