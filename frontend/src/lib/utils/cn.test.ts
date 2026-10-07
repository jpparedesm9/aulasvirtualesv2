import { cn } from './cn';

describe('cn', () => {
  it('merges conflicting tailwind classes keeping the last one', () => {
    expect(cn('p-4', 'p-6')).toBe('p-6');
  });
  it('drops falsy values', () => {
    expect(cn('a', false && 'b', undefined, 'c')).toBe('a c');
  });
  it('keeps custom font-size tokens next to text colors', () => {
    expect(cn('text-stat', 'text-fg-primary')).toBe('text-stat text-fg-primary');
    expect(cn('text-xs', 'text-2xs')).toBe('text-2xs');
  });
  it('dedupes custom spacing tokens', () => {
    expect(cn('size-icon', 'size-8')).toBe('size-8');
    expect(cn('h-control', 'h-control-lg')).toBe('h-control-lg');
  });
});
