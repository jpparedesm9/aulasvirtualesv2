import { ecuadorIdKind, isValidEcuadorId, matchesIdType, normalizeEcuadorId } from './ecuador-id';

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

  it('only accepts 10 or 13 digits', () => {
    expect(isValidEcuadorId('1710034065002')).toBe(true);
    expect(isValidEcuadorId('1710034065000')).toBe(false);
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

describe('ecuadorIdKind', () => {
  it('tells the recognized type (same vectors as EcuadorIdTest)', () => {
    expect(ecuadorIdKind('1710034065')).toBe('CEDULA');
    expect(ecuadorIdKind('1710034065001')).toBe('RUC_NATURAL');
    expect(ecuadorIdKind('1710034065002')).toBe('RUC_NATURAL');
    expect(ecuadorIdKind('1710034065000')).toBeNull();
    expect(ecuadorIdKind('1791234561001')).toBe('RUC_COMPANY');
    expect(ecuadorIdKind('1791234562001')).toBeNull();
    expect(ecuadorIdKind('1791234561000')).toBeNull();
    expect(ecuadorIdKind('1760001200001')).toBe('RUC_PUBLIC');
    expect(ecuadorIdKind('1760001200000')).toBeNull();
    expect(ecuadorIdKind(' 179-1234561 001 ')).toBe('RUC_COMPANY');
  });

  it('company and public RUC need a valid province, check digit and length', () => {
    expect(ecuadorIdKind('9991234561001')).toBeNull();
    expect(ecuadorIdKind('1760001210001')).toBeNull();
    expect(ecuadorIdKind('179123456100')).toBeNull();
    expect(ecuadorIdKind('17912345610010')).toBeNull();
    expect(ecuadorIdKind('')).toBeNull();
  });

  it('a check value of 10 is never valid (same vectors as EcuadorIdTest)', () => {
    // sociedad: 1·4 + 7·3 + 9·2 + 1·2 = 45; 45 mod 11 = 1 → 10, que no cabe en el décimo dígito
    for (let tenth = 0; tenth <= 9; tenth++) expect(ecuadorIdKind(`179000001${tenth}001`)).toBeNull();
    // pública: 1·3 + 7·2 + 6·7 + 4·2 = 67; 67 mod 11 = 1 → 10, que no cabe en el noveno dígito
    for (let ninth = 0; ninth <= 9; ninth++) expect(ecuadorIdKind(`17600004${ninth}0001`)).toBeNull();
  });
});

describe('matchesIdType', () => {
  it('requires the chosen type to match the recognized one', () => {
    expect(matchesIdType('CEDULA', '1710034065')).toBe(true);
    expect(matchesIdType('CEDULA', '1791234561001')).toBe(false);
    expect(matchesIdType('CEDULA', '1710034065001')).toBe(false);
    expect(matchesIdType('RUC', '1791234561001')).toBe(true);
    expect(matchesIdType('RUC', '1710034065001')).toBe(true);
    expect(matchesIdType('RUC', '1760001200001')).toBe(true);
    expect(matchesIdType('RUC', '1710034065')).toBe(false);
  });
});
