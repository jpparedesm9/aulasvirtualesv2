import { returnProvider } from './provider';

describe('returnProvider', () => {
  it('a return with only `sub` (the one /pagar sends) is PagoPlux', () => {
    expect(returnProvider({ sub: '0a1b2c3d-0000-4000-8000-000000000001' })).toBe('PAGOPLUX');
    expect(returnProvider({})).toBe('PAGOPLUX');
  });

  it.each(['subscription_id', 'ba_token', 'token'])('the %s parameter PayPal appends to its return_url makes it PayPal', (key) => {
    expect(returnProvider({ sub: '0a1b2c3d-0000-4000-8000-000000000001', [key]: 'x' })).toBe('PAYPAL');
    expect(returnProvider({ [key]: ['x'] })).toBe('PAYPAL');
  });

  it('an empty value does not count', () => {
    expect(returnProvider({ token: '' })).toBe('PAGOPLUX');
    expect(returnProvider({ token: undefined })).toBe('PAGOPLUX');
  });
});
