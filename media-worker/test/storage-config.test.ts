import { describe, expect, it } from 'vitest';
import { encodeKey, objectUrl, parseStorageConfig } from '../src/storage-config';

const OK = { endpoint: 'https://s3.bhs.io.cloud.ovh.net', region: 'bhs', bucket: 'aulas', accessKeyId: 'AK', secretAccessKey: 'SK', pathStyle: true };

describe('parseStorageConfig', () => {
  it('acepta el JSON completo y quita la barra final del endpoint', () => {
    expect(parseStorageConfig(JSON.stringify({ ...OK, endpoint: OK.endpoint + '/' }))).toEqual(OK);
  });
  it('admite http solo en localhost y 127.0.0.1 (MinIO local)', () => {
    expect(parseStorageConfig(JSON.stringify({ ...OK, endpoint: 'http://127.0.0.1:9000' }))?.endpoint).toBe('http://127.0.0.1:9000');
    expect(parseStorageConfig(JSON.stringify({ ...OK, endpoint: 'http://localhost:9000' }))?.endpoint).toBe('http://localhost:9000');
  });
  it.each([
    undefined, '', '   ', '{', '[]', 'null',
    JSON.stringify({ ...OK, endpoint: 'http://s3.example' }),      // https only
    JSON.stringify({ ...OK, endpoint: 'https://s3.example/path' }), // origin only, no path
    JSON.stringify({ ...OK, endpoint: 'https://s3.example?x=1' }),  // no query
    JSON.stringify({ ...OK, bucket: '' }),
    JSON.stringify({ ...OK, secretAccessKey: undefined }),
    JSON.stringify({ ...OK, pathStyle: 'yes' }),
  ])('devuelve null con %s', (raw) => { expect(parseStorageConfig(raw as string | undefined)).toBeNull(); });
});

describe('encodeKey y objectUrl', () => {
  it('codifica cada segmento con RFC 3986 estricto y conserva las barras', () => {
    expect(encodeKey("t/x/a b/c+d/(é)'!*.html")).toBe('t/x/a%20b/c%2Bd/%28%C3%A9%29%27%21%2A.html');
  });
  it('estilo de ruta y estilo de host virtual', () => {
    expect(objectUrl(OK, 'k/a b')).toBe('https://s3.bhs.io.cloud.ovh.net/aulas/k/a%20b');
    expect(objectUrl({ ...OK, pathStyle: false }, 'k')).toBe('https://aulas.s3.bhs.io.cloud.ovh.net/k');
  });
});
