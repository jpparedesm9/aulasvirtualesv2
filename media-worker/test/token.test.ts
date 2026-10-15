import { describe, expect, it } from 'vitest';
import { KEY_PATTERN, sign, timingSafeEqualHex, verify } from '../src/token';

const SECRET = 'test-signing-key';
const KEY = 't/00000000-0000-0000-0000-000000000001/prv/2026/00000000-0000-0000-0000-000000000002';
const EXP = 1760000000;
const SIG = '1a0549f1fa4579082f3c266cb304ac999a905ce777270a43099c3143619c0cbd';

describe('token', () => {
  it('firma igual que el backend (vector compartido)', async () => { expect(await sign(SECRET, KEY, EXP)).toBe(SIG); });
  it('acepta una firma vigente y rechaza caducada o distinta', async () => {
    expect(await verify(SECRET, KEY, EXP, SIG, EXP - 1)).toBe('ok');
    expect(await verify(SECRET, KEY, EXP, SIG, EXP)).toBe('expired');          // exp inclusivo: now >= exp caduca
    expect(await verify(SECRET, KEY, EXP, SIG.replace(/^1a/, '2b'), EXP - 1)).toBe('invalid');
    expect(await verify('otra', KEY, EXP, SIG, EXP - 1)).toBe('invalid');
    expect(await verify(SECRET, KEY, EXP + 1, SIG, EXP - 1)).toBe('invalid');  // el exp forma parte de lo firmado
  });
  it('compara hex en tiempo constante y rechaza longitudes distintas', () => {
    expect(timingSafeEqualHex(SIG, SIG)).toBe(true);
    expect(timingSafeEqualHex(SIG, SIG.slice(0, 63))).toBe(false);
    expect(timingSafeEqualHex(SIG, 'ff' + SIG.slice(2))).toBe(false);
  });
  it('solo acepta claves privadas con la forma t/<uuid>/prv/<año>/<uuid>', () => {
    expect(KEY_PATTERN.test(KEY)).toBe(true);
    for (const bad of [KEY.replace('/prv/', '/pub/'), KEY.toUpperCase(), 't/../prv/2026/x', KEY + '/', '/' + KEY, KEY.replace('/2026/', '/26/')]) expect(KEY_PATTERN.test(bad)).toBe(false);
  });
});
