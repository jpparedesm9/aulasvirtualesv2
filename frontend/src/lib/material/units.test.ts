import { bytesToMb, mbToBytes, parseMb } from './units';

describe('quota units', () => {
  it('converts between bytes and MiB and validates input', () => {
    expect(bytesToMb(209_715_200)).toBe(200);
    expect(mbToBytes(5120)).toBe(5_368_709_120);
    expect(parseMb(' 200 ')).toBe(200);
    expect(parseMb('0')).toBeNull();
    expect(parseMb('1.5')).toBeNull();
    expect(parseMb('-3')).toBeNull();
    expect(parseMb('abc')).toBeNull();
    // Tope alineado con el backend: 2^50 bytes = 2^30 MiB.
    expect(parseMb('1073741824')).toBe(1_073_741_824);
    expect(parseMb('1073741825')).toBeNull();
  });
});
