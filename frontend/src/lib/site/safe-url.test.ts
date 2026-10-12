import { describe, expect, it } from 'vitest';
import { isSafeUrl, safeAssetUrl, safeHref, safeMarkdownHref, unsafeMarkdownLinks } from './safe-url';

// Casos portados de backend SafeUrlPolicyTest: ambas implementaciones deben coincidir.
const SAFE = ['/', '/courses', '/a/b?x=1#y', 'https://ejemplo.org', 'https://ejemplo.org/a?b=c', 'https://sub.ejemplo.org:8443/x',
  'HTTPS://EJEMPLO.ORG/a', 'Https://ejemplo.org', 'https://a.org:65535', 'https://xn--bcher-kva.example/x', 'https://1.2.3.4:80', 'https://a.b/c'];

const UNSAFE = ['', ' ', 'javascript:alert(1)', 'JaVaScRiPt:alert(1)', 'data:text/html,x', 'vbscript:x', 'mailto:a@b.org', 'http://ejemplo.org',
  'HTTP://x', '//evil.example', '///evil.example', '/\\evil.example', '\\\\evil.example', 'https://', 'https:///x', 'https:// ejemplo.org',
  'https://user@ejemplo.org', 'https://:443/x', 'https://eje mplo.org', ' /courses', '/courses ', '/a\nb', '/a\tb', '/a\u0000b', '/a\u007fb',
  '/a\u0085b', '/a b', 'courses', '#ancla', 'https:ejemplo.org', 'ftp://x.org', 'java\tscript:alert(1)', 'https://a..b', 'https://a.org.',
  'https://-a.org', 'https://a-.org', 'https://a.org:0', 'https://a.org:65536', 'https://a.org:99999', 'https://a.org:', 'https://a.org:8x',
  'https://a_b.org', '/a b', '/a​b', '/a b'];

describe('isSafeUrl', () => {
  it.each(SAFE)('acepta %s', (u) => expect(isSafeUrl(u)).toBe(true));
  it.each(UNSAFE)('rechaza %j', (u) => expect(isSafeUrl(u)).toBe(false));
  it('rechaza null y undefined', () => {
    expect(isSafeUrl(null)).toBe(false);
    expect(isSafeUrl(undefined)).toBe(false);
  });
  it('limita la longitud a 2048', () => {
    expect(isSafeUrl('/' + 'a'.repeat(2047))).toBe(true);
    expect(isSafeUrl('/' + 'a'.repeat(2048))).toBe(false);
    expect(isSafeUrl('https://ejemplo.org/' + 'a'.repeat(2028))).toBe(true);
    expect(isSafeUrl('https://ejemplo.org/' + 'a'.repeat(2029))).toBe(false);
  });
});

describe('safeHref', () => {
  it('devuelve la URL si es segura y null si no', () => {
    expect(safeHref('/ok')).toBe('/ok');
    expect(safeHref('https://a.b/c')).toBe('https://a.b/c');
    for (const u of ['javascript:alert(1)', 'data:text/html,x', '//x', 'https://', 'vbscript:x', '/a\\b', ' /x']) {
      expect(safeHref(u), u).toBeNull();
    }
  });
  it('acepta & en un href de botón (igual que el backend)', () => {
    expect(safeHref('/a?x=1&y=2')).toBe('/a?x=1&y=2');
  });
});

describe('safeMarkdownHref', () => {
  it('rechaza además destinos con & o barra invertida (entidades/escapes)', () => {
    expect(safeMarkdownHref('/&#47;evil.example')).toBeNull();
    expect(safeMarkdownHref('/a?x=1&y=2')).toBeNull();
    expect(safeMarkdownHref('/a\\b')).toBeNull();
    expect(safeMarkdownHref('/ok')).toBe('/ok');
    expect(safeMarkdownHref('javascript:x')).toBeNull();
  });
});

describe('unsafeMarkdownLinks', () => {
  it('sin enlaces inseguros devuelve vacío', () => {
    expect(unsafeMarkdownLinks('[a](/x) y ![img](https://ejemplo.org/i.png) [b](https://ejemplo.org "titulo") [c](/ok)')).toEqual([]);
    expect(unsafeMarkdownLinks('sin enlaces y 1 < 2 y a <3 y x <')).toEqual([]);
    expect(unsafeMarkdownLinks(null)).toEqual([]);
  });
  it('devuelve los destinos inseguros', () => {
    expect(unsafeMarkdownLinks('[a](javascript:alert(1)) [b](/ok) [c](//evil.example) [d](data:text/html,x)'))
      .toEqual(['javascript:alert(1)', '//evil.example', 'data:text/html,x']);
  });
  it('variantes hostiles', () => {
    expect(unsafeMarkdownLinks('![x](JAVASCRIPT:x)')).toEqual(['JAVASCRIPT:x']);
    expect(unsafeMarkdownLinks('[x](<javascript:x>)')).toContain('javascript:x');
    expect(unsafeMarkdownLinks('[x](  javascript:x  "t")')).toEqual(['javascript:x']);
    expect(unsafeMarkdownLinks('[x]()')).toEqual(['']);
    expect(unsafeMarkdownLinks('[x][r]\n\n[r]: javascript:x')).toContain('javascript:x');
    expect(unsafeMarkdownLinks('ver <javascript:alert(1)> y <https://ejemplo.org>')).toContain('javascript:alert(1)');
    expect(unsafeMarkdownLinks('[x](http://ejemplo.org)')).toEqual(['http://ejemplo.org']);
  });
  it.each([
    '[a [b]](javascript:x)', '[a\\]](javascript:x)', '[![img](/a.png)](javascript:x)', '> [r]: javascript:x\n\n[x][r]',
    '- [r]: javascript:x\n\n[x][r]', '1. [r]: javascript:x', '> - > [r]: javascript:x', '   [r]: javascript:x', '[r]:\njavascript:x',
    '[r]: <javascript:x>', '[x](/&#47;evil.example)', '[x](/&sol;evil.example)', '[x](/a\\/b)', '[x](javascript:x', '[x](<javascript:x',
    '<javascript:x>', '<JAVASCRIPT:x>', '<data:text/html,x>', '[x](\tjavascript:x)', '[x](java\u0000script:x)', '[x](http://a.org)',
    '[foo\nbar]: javascript:x\n\n[foo bar]', '[\nfoo\n]: javascript:x\n\n[foo]', '> [foo\n> bar]: javascript:x',
    '<a href="javascript:x">x</a>', '<img src=x onerror=1>', 'x ]: y', '[a][b]', ' [r]: /ok', '<https://ejemplo.org>', '<b>x</b>',
    '<!-- c -->', '<?php', '[c](</ok>)',
  ])('atrapa %j', (md) => expect(unsafeMarkdownLinks(md)).not.toEqual([]));
  it.each([
    '[a [b]](/ok)', '[![img](/a.png)](https://ejemplo.org/x)', '**negrita** y *cursiva*\n- item [x](/a)\n1. otro', 'a < b', '1 <2', 'x <', 'a <3',
    '- item [con](https://a.org/x_(y)) enlace', '2020. año', '[x](https://a.org/p?q=%2F%2F)', 'a < b > c', '[no enlace] (espacio)',
  ])('tolera %j', (md) => expect(unsafeMarkdownLinks(md)).toEqual([]));
  it('es lineal y no lanza con entradas adversarias', () => {
    const inputs = ['[a]('.repeat(500), '[a](<'.repeat(400), '['.repeat(2000), '[a](' + '('.repeat(2000), ']('.repeat(1000), '<'.repeat(2000),
      '[r]: '.repeat(400), '> '.repeat(1000) + '[r]: x', '[a](' + 'x'.repeat(200_000), '\\'.repeat(5000), '[a](<' + 'x'.repeat(200_000),
      ('[a](' + '('.repeat(40)).repeat(50), '<a' + 'b'.repeat(100_000)];
    const t = Date.now();
    for (const i of inputs) {
      unsafeMarkdownLinks(i);
      isSafeUrl(i);
    }
    expect(Date.now() - t).toBeLessThan(5000);
  });
});

describe('safeAssetUrl', () => {
  it.each([
    'https://cdn.example.com/a.png', '/uploads/a.png', 'http://localhost:59000/aulas/x.png', 'http://127.0.0.1:9000/a', 'http://[::1]:9000/a',
    'http://tenant.localhost:9000/a', 'HTTP://localhost/a',
  ])('accepts %s', (url) => expect(safeAssetUrl(url)).toBe(url));
  it.each([
    'http://evil.example/x.png', 'http://localhost.evil.com/a', 'http://user@localhost/a', 'http://localhost:99999/a', 'http://localhost:/a',
    'http://127.0.0.2/a', 'http://localhost\\@evil.example/a', 'http:///a', 'javascript:alert(1)', 'data:image/png;base64,AAAA', '//evil.example/a', '', null, undefined,
  ])('rejects %s', (url) => expect(safeAssetUrl(url)).toBeNull());

  it.each([
    'http://localhost:0/a', 'http://localhost:65536/a', 'http://localhost:8x/a', 'http://[::1]:0/a', 'http://[::1]:99999/a',
    'http://[::1/a', 'http://[::1]x/a', 'http://[::1]:/a', 'http://[::2]/a', 'http://[::1]@evil.example/a',
    'http://user:pw@localhost/a', 'http://localhost@evil.example/a', 'http://evil.example#@localhost/a', 'http://evil.example?x@localhost/a',
    'http://localhost/a b', 'http://localhost /a', 'http://local host/a', ' http://localhost/a', 'http://localhost/a\tb', 'http://localhost/a\nb',
    'http://localhost/a\u0000b', 'http://localhost/a\u007fb', 'http://localhost/a\u0085b', 'http://localhost/a\u200bb', 'http://localhost/a\u2028b',
    'http://localhost/a\\b', 'http:\\\\localhost/a', 'http:/localhost/a', 'http:localhost/a', 'http:////localhost/a',
    'ｈttp://localhost/a', 'http://ⅼocalhost/a', 'http://locаlhost/a', 'http://localhost\u3002evil.example/a', 'http://tenant..localhost/a',
    'http://-a.localhost/a', 'http://.localhost/a', 'https:///a', 'HTTPS://', 'ftp://localhost/a', 'ws://localhost/a', 'httpſ://localhost/a',
    'http://localhost.', 'http://a_b.localhost/a',
  ])('rechaza la forma hostil %j', (url) => expect(safeAssetUrl(url)).toBeNull());

  it('acepta mayúsculas en el esquema y en el host de desarrollo, con puerto 1 y 65535', () => {
    for (const url of ['HTTP://LOCALHOST:1/a', 'Http://Tenant.LocalHost:65535/a', 'http://[::1]:65535/a', 'http://localhost?x=1', 'http://localhost#y'])
      expect(safeAssetUrl(url), url).toBe(url);
  });

  it('comparte la política de https con isSafeUrl (misma decisión para cualquier https)', () => {
    for (const url of ['https://a.org', 'https://user@a.org', 'https://a.org:0', 'HTTPS://A.ORG/x', 'https://a..b', 'https:// a.org', 'https://a.org/x y'])
      expect(safeAssetUrl(url) !== null, url).toBe(isSafeUrl(url));
  });
});
