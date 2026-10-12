import { describe, expect, it } from 'vitest';
import { filterDirectory, parseDirectory, SAMPLE_DIRECTORY } from './directory';

describe('parseDirectory', () => {
  it('acepta elementos válidos y normaliza los opcionales', () => {
    const out = parseDirectory({ items: [{ name: ' Colegio Río Verde ', hostname: 'rio-verde.aulasvirtuales.cloud', city: ' Riobamba ', kind: 'SCHOOL', courseCount: 18 }] });
    expect(out).toEqual([{ name: 'Colegio Río Verde', hostname: 'rio-verde.aulasvirtuales.cloud', city: 'Riobamba', kind: 'SCHOOL', courseCount: 18, coverUrl: null, logoUrl: null }]);
  });
  it('descarta elementos defectuosos sin romper la lista', () => {
    const out = parseDirectory({ items: [
      { name: 'Bien', hostname: 'bien.aulasvirtuales.cloud', kind: 'COMPANY' },
      { name: 'Host inválido', hostname: 'https://evil.example/x' },
      { name: '', hostname: 'vacio.aulasvirtuales.cloud' },
      null,
    ] });
    expect(out.map((i) => i.name)).toEqual(['Bien']);
  });
  it('un tipo desconocido cae a GENERAL', () => {
    expect(parseDirectory({ items: [{ name: 'X', hostname: 'x.aulasvirtuales.cloud', kind: 'OTRO' }] })[0]!.kind).toBe('GENERAL');
  });
  it('una respuesta que no es la esperada da lista vacía', () => {
    expect(parseDirectory(null)).toEqual([]);
    expect(parseDirectory({ items: 'no' })).toEqual([]);
  });
});

describe('filterDirectory', () => {
  it('filtra por tipo', () => {
    expect(filterDirectory(SAMPLE_DIRECTORY, 'COMPANY', '').every((i) => i.kind === 'COMPANY')).toBe(true);
  });
  it('busca por nombre o ciudad sin acentos ni mayúsculas', () => {
    expect(filterDirectory(SAMPLE_DIRECTORY, 'all', 'rio verde').map((i) => i.city)).toEqual(['Riobamba']);
    expect(filterDirectory(SAMPLE_DIRECTORY, 'all', 'CUENCA')).toHaveLength(1);
  });
  it('combina tipo y texto', () => {
    expect(filterDirectory(SAMPLE_DIRECTORY, 'COMPANY', 'cuenca')).toEqual([]);
  });
});
