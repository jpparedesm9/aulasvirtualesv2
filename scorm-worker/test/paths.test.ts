import { describe, expect, it } from 'vitest';
import { cachePath, objectKey } from '../src/paths';

const TENANT = '00000000-0000-0000-0000-000000000001';
const PKG = '00000000-0000-0000-0000-000000000002';
const claims = { tenantId: TENANT, packageId: PKG };
const PREFIX = `t/${TENANT}/scorm/${PKG}/`;

/** El contrato de `%XX` de `LaunchPaths.decodeStrict` (backend, R15): una sola decodificación, estricta, y NFC. */
describe('paths', () => {
  it('insideThePackageIsTheR2Key', () => {
    expect(objectKey(claims, 'index.html')).toBe(PREFIX + 'index.html');
    expect(objectKey(claims, 'm1/a%20b.html')).toBe(PREFIX + 'm1/a b.html');
    expect(objectKey(claims, 'm%C3%B3dulo/a.html')).toBe(PREFIX + 'm\u00F3dulo/a.html');
    expect(objectKey(claims, 'a%2520b.html')).toBe(PREFIX + 'a%20b.html');   // una sola vez
    expect(objectKey(claims, 'a+b.html')).toBe(PREFIX + 'a+b.html');         // + no es un espacio
    expect(objectKey(claims, 'cafe%CC%81.html')).toBe(PREFIX + 'caf\u00E9.html');   // NFD → NFC, como las rutas del .zip
    expect(objectKey(claims, '%EF%BB%BFa.html')).toBe(PREFIX + '\uFEFFa.html');   // el BOM inicial se conserva, como en Java
  });

  it('outsideThePackageIsNull', () => {
    for (const bad of [
      '..', '../x.html', 'a/../../x.html', '%2e%2e/x.html', '%2E%2E', '.', 'a/./b.html', '%2e/x.html',
      'a//b.html', '/a.html', 'x/', '',
      'a\\b.html', 'a%5Cb.html', 'a%2Fb.html', 'a%2fb.html',
      'a%00.html', 'a\u0001.html', 'a%7F.html', 'a%C2%85.html',
      'a%zz.html', 'a%2.html', 'a%', 'a%C3.html', 'a%FF.html',
      'a%\u0661\u0662.html',                // dígitos no ASCII: solo [0-9A-Fa-f]
    ]) expect(objectKey(claims, bad), JSON.stringify(bad)).toBeNull();
  });

  it('theCachePathHasNoTokenAndOneSpellingPerFile', () => {
    expect(cachePath(claims, 'm1/a%20b.html')).toBe(`/_s/${TENANT}/${PKG}/m1/a%20b.html`);
    expect(cachePath(claims, 'm1/a b.html')).toBe(`/_s/${TENANT}/${PKG}/m1/a%20b.html`);
    expect(cachePath(claims, '%6D1/index.html')).toBe(`/_s/${TENANT}/${PKG}/m1/index.html`);
    expect(cachePath(claims, 'a%3Fb.html')).toBe(`/_s/${TENANT}/${PKG}/a%3Fb.html`);
    expect(cachePath(claims, '../x')).toBeNull();
  });
});
