import { resolveDataSaver } from './mode';

describe('resolveDataSaver', () => {
  it.each([
    [undefined, 'on', 'auto', true],
    [undefined, null, 'auto', false],
    [undefined, 'ON', 'auto', true],
    ['on', null, 'on', true],
    ['off', 'on', 'off', false],
    ['basura', 'on', 'auto', true],
    ['ON', null, 'auto', false],
  ] as const)('resolveDataSaver(%s, %s) → %s/%s', (cookie, header, pref, active) => {
    expect(resolveDataSaver(cookie, header)).toEqual({ pref, active });
  });
});
