import { parseEnrolmentCsv, toInstant } from './csv';

describe('parseEnrolmentCsv', () => {
  it('reads a headered file with the columns in any order', () => {
    expect(parseEnrolmentCsv('rol,login,fin\nstudent,ana,2027-01-01\n')).toEqual([{ login: 'ana', role: 'student', start: undefined, end: '2027-01-01T00:00:00Z' }]);
  });

  it('treats a headerless file positionally and accepts semicolons and quotes', () => {
    expect(parseEnrolmentCsv('"luis; el";teacher;2026-03-01;\r\nana')).toEqual([
      { login: 'luis; el', role: 'teacher', start: '2026-03-01T00:00:00Z', end: undefined },
      { login: 'ana', role: undefined, start: undefined, end: undefined },
    ]);
  });

  it('skips blank lines and returns nothing for empty input', () => {
    expect(parseEnrolmentCsv('')).toEqual([]);
    expect(parseEnrolmentCsv('login\n\n  \n')).toEqual([]);
  });

  it('keeps full ISO instants as they are', () => {
    expect(toInstant('2026-03-01T10:00:00+02:00')).toBe('2026-03-01T10:00:00+02:00');
    expect(toInstant(' ')).toBeUndefined();
  });
});
