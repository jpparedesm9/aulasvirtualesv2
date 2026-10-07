import { resolveLocale } from './locale';

describe('resolveLocale', () => {
  it('prefers cookie, then user, then tenant default, then es', () => {
    expect(resolveLocale({ cookie: 'en', userLocale: 'es', tenantDefault: 'es', supported: ['es', 'en'] })).toBe('en');
    expect(resolveLocale({ cookie: null, userLocale: 'en', tenantDefault: 'es', supported: ['es', 'en'] })).toBe('en');
    expect(resolveLocale({ cookie: null, userLocale: null, tenantDefault: 'en', supported: ['es', 'en'] })).toBe('en');
    expect(resolveLocale({ cookie: null, userLocale: null, tenantDefault: null, supported: ['es', 'en'] })).toBe('es');
  });
  it('ignores unsupported values', () => {
    expect(resolveLocale({ cookie: 'fr', userLocale: 'de', tenantDefault: 'en', supported: ['es', 'en'] })).toBe('en');
    expect(resolveLocale({ cookie: 'en', userLocale: null, tenantDefault: 'es', supported: ['es'] })).toBe('es');
  });
});
