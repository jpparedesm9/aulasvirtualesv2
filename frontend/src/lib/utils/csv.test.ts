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

  it('lee la columna paralelo con cualquiera de sus cabeceras', () => {
    for (const h of ['paralelo', 'group', 'grupo', 'seccion', 'section']) {
      expect(parseEnrolmentCsv(`login,${h}\nana,A1\nluis,\n`)).toEqual([
        { login: 'ana', group: 'A1' },
        { login: 'luis' },
      ]);
    }
    expect(parseEnrolmentCsv('login;role;start;end;paralelo\nana;student;;;Mañana')[0]!.group).toBe('Mañana');
  });

  it('sin cabecera, el paralelo es la quinta columna', () => {
    expect(parseEnrolmentCsv('ana,student,,,B2')[0]!.group).toBe('B2');
  });

  it('sin esa columna, las filas no llevan group', () => {
    const rows = parseEnrolmentCsv('login,role\nana,student\n');
    expect(rows).toHaveLength(1);
    expect('group' in rows[0]!).toBe(false);
    expect('group' in parseEnrolmentCsv('ana,student')[0]!).toBe(false);
  });
});
