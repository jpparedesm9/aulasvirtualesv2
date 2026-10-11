import { isInternalPath } from './internal-path';

describe('isInternalPath', () => {
  it.each(['/courses/c1', '/', '/notifications?x=1#a'])('accepts %s', (link) => expect(isInternalPath(link)).toBe(true));

  it.each([
    [null], [''], ['courses/c1'], ['//evil.test'], ['https://evil.test'], ['javascript:alert(1)'],
    ['/a\\b'], ['/\\evil.test'], ['/a\nb'], ['/a\u0000b'], ['/a\u007fb'], ['/' + 'a'.repeat(512)],
  ])('rejects %j', (link) => expect(isInternalPath(link)).toBe(false));

  it('accepts exactly 512 characters', () => expect(isInternalPath('/' + 'a'.repeat(511))).toBe(true));
});
