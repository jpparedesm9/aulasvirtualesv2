import { formatPoints, formatPercent, parsePoints } from './format';

describe('formatPoints', () => {
  it('muestra 2 decimales con el separador del idioma y sin agrupar miles', () => {
    expect(formatPoints(8.5, 'es')).toBe('8,50');
    expect(formatPoints(8.5, 'en')).toBe('8.50');
    expect(formatPoints(1000, 'es')).toBe('1000,00');
    expect(formatPoints(0, 'es')).toBe('0,00');
  });

  it('«sin nota» es una raya, nunca 0', () => {
    expect(formatPoints(null, 'es')).toBe('—');
    expect(formatPoints(undefined, 'es')).toBe('—');
  });
});

describe('formatPercent', () => {
  it('porcentaje con hasta 2 decimales', () => {
    expect(formatPercent(33.33, 'es')).toBe('33,33\u00a0%');
    expect(formatPercent(50, 'en')).toBe('50%');
  });
});

describe('parsePoints', () => {
  it('acepta coma o punto decimal', () => {
    expect(parsePoints('8,5', 10)).toEqual({ kind: 'value', value: 8.5 });
    expect(parsePoints(' 8.5 ', 10)).toEqual({ kind: 'value', value: 8.5 });
    expect(parsePoints('10', 10)).toEqual({ kind: 'value', value: 10 });
    expect(parsePoints('0', 10)).toEqual({ kind: 'value', value: 0 });
  });

  it('vacío borra la nota', () => {
    expect(parsePoints('', 10)).toEqual({ kind: 'empty' });
    expect(parsePoints('   ', 10)).toEqual({ kind: 'empty' });
  });

  it('valida número, 2 decimales y el rango 0..máximo', () => {
    expect(parsePoints('abc', 10)).toEqual({ kind: 'error', reason: 'not_a_number' });
    expect(parsePoints('8,5,1', 10)).toEqual({ kind: 'error', reason: 'not_a_number' });
    expect(parsePoints('1e2', 10)).toEqual({ kind: 'error', reason: 'not_a_number' });
    expect(parsePoints('8,555', 10)).toEqual({ kind: 'error', reason: 'too_many_decimals' });
    expect(parsePoints('-1', 10)).toEqual({ kind: 'error', reason: 'negative' });
    expect(parsePoints('10,01', 10)).toEqual({ kind: 'error', reason: 'above_max' });
  });
});
