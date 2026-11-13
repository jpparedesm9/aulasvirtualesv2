import { formatDecimal, formatPoints, formatPercent, parseDecimal, parsePoints } from './format';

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

describe('parseDecimal', () => {
  const pct = { min: 0, max: 100 };
  it('acepta coma o punto con hasta 2 decimales y devuelve centésimas exactas', () => {
    expect(parseDecimal('33,33', pct)).toEqual({ kind: 'value', cents: 3333 });
    expect(parseDecimal('33.3', pct)).toEqual({ kind: 'value', cents: 3330 });
    expect(parseDecimal(' 40 ', pct)).toEqual({ kind: 'value', cents: 4000 });
    expect(parseDecimal('12,500', pct)).toEqual({ kind: 'value', cents: 1250 });
    expect(parseDecimal('', pct)).toEqual({ kind: 'empty' });
  });

  it('rechaza más de 2 decimales, texto y fuera de rango', () => {
    expect(parseDecimal('1,234', pct)).toEqual({ kind: 'error', reason: 'too_many_decimals' });
    expect(parseDecimal('abc', pct)).toEqual({ kind: 'error', reason: 'not_a_number' });
    expect(parseDecimal('-1', pct)).toEqual({ kind: 'error', reason: 'out_of_range' });
    expect(parseDecimal('100,01', pct)).toEqual({ kind: 'error', reason: 'out_of_range' });
    expect(parseDecimal('0', { min: 0, max: 1000, minExclusive: true })).toEqual({ kind: 'error', reason: 'out_of_range' });
  });

  it('formatDecimal deja el separador del idioma sin ceros de relleno', () => {
    expect(formatDecimal(40, 'es')).toBe('40');
    expect(formatDecimal(33.33, 'es')).toBe('33,33');
    expect(formatDecimal(12.5, 'en')).toBe('12.5');
  });
});
