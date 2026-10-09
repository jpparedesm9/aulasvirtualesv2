import { renderHook } from '@testing-library/react';
import type { SiteBlock, SiteContent } from '@/lib/site/types';
import { useEditorValidity, validateBlock } from './validate';

const ctx = { defaultLocale: 'es', locales: ['es', 'en'] as const };
const spacer = (id: string): SiteBlock => ({ id, type: 'spacer', props: { size: 'M' } });
const cta = (id: string, href: string, label = 'Ir'): SiteBlock => ({ id, type: 'cta', props: { title: { es: 'T' }, text: { es: 'x' }, button: { label: { es: label }, href } } });

describe('validateBlock', () => {
  it('returns no issues for a valid block', () => {
    expect(validateBlock(cta('a', '/login'), ctx)).toEqual([]);
  });

  it('reports issues with paths relative to the block', () => {
    const issues = validateBlock(cta('a', 'javascript:x'), ctx);
    expect(issues.map((i) => i.path.join('.'))).toEqual(['props.button.href']);
  });

  it('reports a blank default-locale text', () => {
    const issues = validateBlock(cta('a', '/login', ''), ctx);
    expect(issues.some((i) => i.path.join('.') === 'props.button.label.es')).toBe(true);
  });
});

describe('useEditorValidity', () => {
  const content = (blocks: SiteBlock[]): SiteContent => ({ schemaVersion: 1, blocks });

  it('is valid for a valid document', () => {
    const { result } = renderHook(() => useEditorValidity(content([spacer('a'), cta('b', 'https://a.b/c')]), ctx));
    expect(result.current).toMatchObject({ valid: true, invalidBlockIds: [] });
  });

  it('lists the invalid blocks of the whole document', () => {
    const { result } = renderHook(() => useEditorValidity(content([cta('a', '//evil.com'), spacer('b'), cta('c', '/ok', '')]), ctx));
    expect(result.current.valid).toBe(false);
    expect(result.current.invalidBlockIds).toEqual(['a', 'c']);
  });

  it('is valid for an empty document', () => {
    const { result } = renderHook(() => useEditorValidity(content([]), ctx));
    expect(result.current.valid).toBe(true);
  });
});

describe('document-level problems', () => {
  const content = (blocks: SiteBlock[]): SiteContent => ({ schemaVersion: 1, blocks });
  it('reports a too-large document as documentError and not valid', () => {
    const big = (id: string): SiteBlock => ({ id, type: 'richText', props: { markdown: { es: '€'.repeat(2000) } } });
    const { result } = renderHook(() => useEditorValidity(content(Array.from({ length: 40 }, (_, i) => big('b' + i))), ctx));
    expect(result.current.valid).toBe(false);
    expect(result.current.documentError).toBe('tooLarge');
  });
  it('reports too many blocks', () => {
    const { result } = renderHook(() => useEditorValidity(content(Array.from({ length: 41 }, (_, i) => spacer('b' + i))), ctx));
    expect(result.current.valid).toBe(false);
    expect(result.current.documentError).toBe('tooManyBlocks');
  });
  it('has no documentError for a valid or block-only-invalid document', () => {
    expect(renderHook(() => useEditorValidity(content([spacer('a')]), ctx)).result.current.documentError).toBeNull();
    expect(renderHook(() => useEditorValidity(content([cta('a', '//x')]), ctx)).result.current.documentError).toBeNull();
  });
  it('does not throw when the default locale is not among the locales', () => {
    const odd = { defaultLocale: 'es', locales: ['en'] as const };
    expect(() => validateBlock(cta('a', '/x'), odd)).not.toThrow();
    const { result } = renderHook(() => useEditorValidity(content([cta('a', '/x')]), odd));
    expect(result.current.valid).toBe(true);
  });
});
