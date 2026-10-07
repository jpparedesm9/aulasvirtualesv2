import { isActive } from '../nav-config';

describe('isActive', () => {
  it('exact matches only the same path', () => {
    expect(isActive('/', '/', true)).toBe(true);
    expect(isActive('/', '/admin', true)).toBe(false);
  });
  it('prefix matches the path and its children on segment boundaries', () => {
    expect(isActive('/admin', '/admin')).toBe(true);
    expect(isActive('/admin', '/admin/users')).toBe(true);
    expect(isActive('/admin', '/administration')).toBe(false);
    expect(isActive('/admin/users', '/admin')).toBe(false);
  });
});
