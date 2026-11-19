import { ALLOWED_RETURN, checkoutUrl, goToCheckout, isIntentId, safeReturn, withIntent } from './checkout-url';

const SUB = '0b6f4d1e-2c3a-4b5d-8e9f-a1b2c3d4e5f6';

describe('withIntent', () => {
  const base = 'https://inst.example/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY&return=%2Fadmin%2Fbilling';

  it('sets, replaces and removes only the intent parameter', () => {
    const set = withIntent(base, SUB);
    expect(set).toBe(`/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY&return=%2Fadmin%2Fbilling&intent=${SUB}`);
    expect(withIntent(`https://inst.example${set}`, 'a0b6f4d1-2c3a-4b5d-8e9f-a1b2c3d4e5f6')).toContain('intent=a0b6f4d1-2c3a-4b5d-8e9f-a1b2c3d4e5f6');
    expect(withIntent(`https://inst.example${set}`, null)).toBe('/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY&return=%2Fadmin%2Fbilling');
  });

  it('never puts anything but a UUID in the URL', () => {
    for (const bad of ['i1', 'ana@x.test', '1710034065', `${SUB}&x=1`, '', ' ']) {
      expect(new URL(withIntent(base, bad), 'https://inst.example').searchParams.has('intent')).toBe(false);
    }
    expect(isIntentId(SUB)).toBe(true);
    expect(isIntentId(SUB.toUpperCase())).toBe(true);
    expect(isIntentId(42)).toBe(false);
  });
});

describe('checkoutUrl', () => {
  it('buildsEncodedUrl', () => {
    // la misma forma que la payUrl del backend (MembershipJoinService): return codificado con URLEncoder
    expect(checkoutUrl('MEMBERSHIP', SUB, `/unirse/retorno?sub=${SUB}`))
      .toBe(`/pagar?purpose=MEMBERSHIP&ref=${SUB}&return=%2Funirse%2Fretorno%3Fsub%3D${SUB}`);
    expect(checkoutUrl('MEMBERSHIP', SUB, '/profile/membership')).toBe(`/pagar?purpose=MEMBERSHIP&ref=${SUB}&return=%2Fprofile%2Fmembership`);
    expect(checkoutUrl('PLAN', 'BASIC:ANNUAL', '/admin/billing')).toBe('/pagar?purpose=PLAN&ref=BASIC%3AANNUAL&return=%2Fadmin%2Fbilling');
    expect(checkoutUrl('PACK', 'AI&x=1', '/admin/billing')).toBe('/pagar?purpose=PACK&ref=AI%26x%3D1&return=%2Fadmin%2Fbilling');
  });

  it('round-trips through URLSearchParams', () => {
    const u = new URL(checkoutUrl('PLAN', 'PRO:MONTHLY', '/admin/billing'), 'https://inst.example');
    expect(u.pathname).toBe('/pagar');
    expect(u.searchParams.get('purpose')).toBe('PLAN');
    expect(u.searchParams.get('ref')).toBe('PRO:MONTHLY');
    expect(safeReturn(u.searchParams.get('return'))).toBe('/admin/billing');
  });

  it('never embeds a foreign return: it is sanitized first', () => {
    expect(checkoutUrl('PLAN', 'PRO:MONTHLY', 'https://evil.example')).toBe('/pagar?purpose=PLAN&ref=PRO%3AMONTHLY&return=%2F');
  });
});

describe('safeReturn', () => {
  it('keeps the allowed internal paths', () => {
    expect(ALLOWED_RETURN).toEqual(['/admin/billing', '/profile/membership', '/unirse/retorno']);
    for (const p of ALLOWED_RETURN) expect(safeReturn(p)).toBe(p);
    expect(safeReturn(`/unirse/retorno?sub=${SUB}`)).toBe(`/unirse/retorno?sub=${SUB}`);
    expect(safeReturn(`/unirse/retorno?sub=${SUB.toUpperCase()}`)).toBe(`/unirse/retorno?sub=${SUB.toUpperCase()}`);
  });

  it('drops any query except a uuid-like sub on /unirse/retorno', () => {
    expect(safeReturn('/admin/billing?paypal=return')).toBe('/admin/billing');
    expect(safeReturn('/profile/membership#x')).toBe('/profile/membership');
    expect(safeReturn('/unirse/retorno?sub=nope')).toBe('/unirse/retorno');
    expect(safeReturn(`/unirse/retorno?sub=${SUB}&next=https://evil.example`)).toBe('/unirse/retorno');
    expect(safeReturn(`/unirse/retorno?x=1&sub=${SUB}`)).toBe('/unirse/retorno');
  });

  it('rejectsForeignReturn', () => {
    const attacks = [
      null, '', ' ', 'https://evil.example', 'http://evil.example/admin/billing', '//evil.example', '//evil.example/admin/billing',
      '/\\evil.example', '\\\\evil.example', '/\\/evil.example', 'javascript:alert(1)', 'JavaScript:alert(1)', 'data:text/html,x',
      '%2F%2Fevil.example', '/%2F/evil.example', '%2Fadmin%2Fbilling', '/admin/billing/../../evil', '/admin/billing/', '/admin/billingx',
      '/admin/billing/evil', '/ADMIN/BILLING', ' /admin/billing', '/admin/billing\n', '/admin//billing', 'admin/billing', '/unirse',
      '/unirse/retorno/../../evil', '/\t/evil.example', '/courses', '/', '/pagar?purpose=PLAN',
    ];
    for (const raw of attacks) expect(safeReturn(raw)).toBe('/');
  });
});

describe('goToCheckout', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('does a full navigation to /pagar only', () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    goToCheckout('/pagar?purpose=PLAN&ref=PRO%3AMONTHLY&return=%2Fadmin%2Fbilling');
    expect(assign).toHaveBeenCalledWith('/pagar?purpose=PLAN&ref=PRO%3AMONTHLY&return=%2Fadmin%2Fbilling');
  });

  it('refuses anything else', () => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    for (const url of ['https://evil.example/pagar?x', '//evil.example/pagar?', '/pagarx?x', '/pagar', '/pagar/?x', '/admin/billing', 'javascript:alert(1)', ' /pagar?x']) {
      expect(() => goToCheckout(url)).toThrow();
    }
    expect(assign).not.toHaveBeenCalled();
  });
});
