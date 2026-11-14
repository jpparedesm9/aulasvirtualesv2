import { describe, expect, it } from 'vitest';
import { parse, sign, verify } from '../src/token';

/** El vector de `ContentTokensTest.sharedVectorWithTheWorker` (backend): si cambia allí, cambia aquí. */
const KEY = 'test-scorm-key';
const TENANT = '00000000-0000-0000-0000-000000000001';
const PKG = '00000000-0000-0000-0000-000000000002';
const USER = '00000000-0000-0000-0000-000000000003';
const ORIGIN = 'https://acme.aulasvirtuales.cloud';
const EXP = 1760000000;
const TOKEN = 'v1.00000000-0000-0000-0000-000000000001.00000000-0000-0000-0000-000000000002.00000000-0000-0000-0000-000000000003.'
  + 'aHR0cHM6Ly9hY21lLmF1bGFzdmlydHVhbGVzLmNsb3Vk.1760000000.44ba7f097a1cae8b83c3fec6753587091858763f15fc2ba498213362893c3f6a';

const ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
const b64url = (s: string) => btoa(String.fromCharCode(...new TextEncoder().encode(s))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
/** La misma cadena con un bit de cola a 1: decodifica a los mismos bytes, pero no es la escritura canónica. */
const nonCanonical = (s: string) => {
  const c = b64url(s);
  return c.slice(0, -1) + ALPHABET[ALPHABET.indexOf(c.at(-1)!) ^ 1];
};

describe('token', () => {
  it('sharedVectorWithTheBackend', async () => {
    expect(await sign(KEY, TENANT, PKG, USER, ORIGIN, EXP)).toBe(TOKEN);
    expect(await verify(KEY, TOKEN, EXP - 1)).toEqual({ tenantId: TENANT, packageId: PKG, userId: USER, origin: ORIGIN, exp: EXP });
  });

  it('rejectsExpiredOrTampered', async () => {
    expect(await verify(KEY, TOKEN, EXP)).toBeNull();                   // vale mientras now < exp
    expect(await verify('otra-clave', TOKEN, EXP - 1)).toBeNull();
    expect(await verify('', TOKEN, EXP - 1)).toBeNull();
    const parts = TOKEN.split('.');
    const swap = (i: number, v: string) => parts.map((p, j) => (j === i ? v : p)).join('.');
    expect(await verify(KEY, swap(2, '00000000-0000-0000-0000-000000000009'), EXP - 1)).toBeNull();   // otro paquete
    expect(await verify(KEY, swap(3, '00000000-0000-0000-0000-000000000009'), EXP - 1)).toBeNull();   // otra persona
    expect(await verify(KEY, swap(4, btoa('https://evil.example').replace(/=+$/, '')), EXP - 1)).toBeNull();
    expect(await verify(KEY, swap(5, String(EXP + 3600)), EXP - 1)).toBeNull();
    expect(await verify(KEY, swap(6, 'f' + parts[6]!.slice(1)), EXP - 1)).toBeNull();
  });

  it('acceptsOnlyTheExactFormTheBackendAccepts', () => {
    expect(parse(TOKEN)).not.toBeNull();
    const parts = TOKEN.split('.');
    const swap = (i: number, v: string) => parts.map((p, j) => (j === i ? v : p)).join('.');
    for (const bad of [
      swap(0, 'v2'),
      swap(1, '0000000A-0000-0000-0000-000000000001'),  // UUID no canónico (mayúsculas)
      swap(1, TENANT.replace(/-/g, '')),
      swap(4, parts[4] + '='),                          // relleno
      swap(4, parts[4]!.replace('a', '+')),             // base64 estándar, no url
      swap(4, nonCanonical('https://a.b')),             // bits de cola distintos de cero: no es la escritura canónica
      swap(4, '__5B'),                                  // bytes FF FE 41: UTF-8 inválido
      swap(5, '01760000000'),                           // ceros a la izquierda
      swap(5, '1'.repeat(19)),                          // más de 18 dígitos
      swap(5, '-1'),
      swap(6, parts[6]!.toUpperCase()),                 // firma en mayúsculas
      swap(6, parts[6]!.slice(1)),
      TOKEN + '.x',
      TOKEN.split('.').slice(0, 6).join('.'),
      '',
    ]) expect(parse(bad), bad).toBeNull();
    expect(parse(swap(5, '0'))).not.toBeNull();
    expect(parse(swap(4, b64url('https://a.b')))).not.toBeNull();
  });
});
