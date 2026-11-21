import { forgetCheckout, lastCheckout, lastProvider, rememberCheckout, rememberProvider } from './checkout-memory';

describe('checkout-memory', () => {
  beforeEach(() => { vi.restoreAllMocks(); window.localStorage.clear(); window.sessionStorage.clear(); });

  it('remembers only the provider word and the purpose and ref of the last PayPal checkout', () => {
    expect(lastProvider()).toBeNull();
    rememberProvider('PAYPAL');
    expect(window.localStorage.getItem('checkout:provider')).toBe('PAYPAL');
    expect(lastProvider()).toBe('PAYPAL');
    rememberCheckout({ purpose: 'PACK', ref: 'AI_1000' });
    expect(lastCheckout()).toEqual({ purpose: 'PACK', ref: 'AI_1000' });
    forgetCheckout();
    expect(lastCheckout()).toBeNull();
  });

  it('ignores stored values that do not have the expected shape', () => {
    window.localStorage.setItem('checkout:provider', 'STRIPE');
    expect(lastProvider()).toBeNull();
    for (const raw of ['no-json', '"PACK"', '{"purpose":"OTHER","ref":"x"}', '{"purpose":"PACK","ref":"../admin"}', '{"purpose":"PACK"}']) {
      window.sessionStorage.setItem('checkout:last', raw);
      expect(lastCheckout()).toBeNull();
    }
  });

  it('a blocked storage means no memory and never throws', () => {
    const blocked = () => { throw new DOMException('blocked', 'SecurityError'); };
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(blocked);
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(blocked);
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(blocked);
    expect(() => rememberProvider('PAGOPLUX')).not.toThrow();
    expect(() => rememberCheckout({ purpose: 'PLAN', ref: 'PRO:MONTHLY' })).not.toThrow();
    expect(() => forgetCheckout()).not.toThrow();
    expect(lastProvider()).toBeNull();
    expect(lastCheckout()).toBeNull();
  });
});
