import { cn } from './cn';

describe('cn', () => {
  it('merges conflicting tailwind classes keeping the last one', () => {
    expect(cn('p-4', 'p-6')).toBe('p-6');
  });
  it('drops falsy values', () => {
    expect(cn('a', false && 'b', undefined, 'c')).toBe('a c');
  });
});
