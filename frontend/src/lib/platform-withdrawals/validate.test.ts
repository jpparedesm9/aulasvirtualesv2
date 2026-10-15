import { REASON_MAX, REFERENCE_MAX, checkFreeText } from './validate';

describe('checkFreeText', () => {
  it('trims and accepts ordinary text', () => {
    expect(checkFreeText('  PP-123  ', REFERENCE_MAX)).toEqual({ ok: true, value: 'PP-123' });
  });

  it('requires a non-blank value', () => {
    expect(checkFreeText('   ', REFERENCE_MAX)).toEqual({ ok: false, error: 'required' });
  });

  it('bounds the length after trimming', () => {
    expect(checkFreeText(`${'a'.repeat(REFERENCE_MAX)} `, REFERENCE_MAX).ok).toBe(true);
    expect(checkFreeText('a'.repeat(REFERENCE_MAX + 1), REFERENCE_MAX)).toEqual({ ok: false, error: 'tooLong' });
    expect(checkFreeText('a'.repeat(REASON_MAX + 1), REASON_MAX)).toEqual({ ok: false, error: 'tooLong' });
  });

  it.each([['newline', 'a\nb'], ['tab', 'a\tb'], ['NUL', 'a\u0000b'], ['line separator', 'a\u2028b'], ['bidi override', 'a\u202Eb'], ['bidi isolate', 'a\u2066b']])(
    'rejects %s', (_name, text) => { expect(checkFreeText(text, REASON_MAX)).toEqual({ ok: false, error: 'invalidChars' }); });

  it('keeps accents and emoji', () => {
    expect(checkFreeText('Cuenta no coincide: ñandú 🙂', REASON_MAX).ok).toBe(true);
  });
});
