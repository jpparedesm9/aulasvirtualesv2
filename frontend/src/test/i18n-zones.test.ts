import { analyzeZones } from './i18n-zones';

const client = (body: string) => `'use client';\n${body}`;
const uses = (ns: string) => `import { useTranslations } from 'next-intl';\nexport function C() { const t = useTranslations('${ns}'); return t('x'); }`;
const ROOT = { root: { dir: 'app' } };

describe('analyzeZones', () => {
  it('counts a namespace used by a client component imported from a page', () => {
    const r = analyzeZones({
      'app/layout.tsx': 'export default function L() { return null; }',
      'app/page.tsx': `import { C } from '@/components/c';\nexport default function P() { return <C />; }`,
      'components/c.tsx': client(uses('auth')),
    }, ROOT);
    expect(r.namespaces).toEqual({ root: ['auth'] });
    expect(r.violations).toEqual([]);
  });

  it('ignores a hook used by a component that only renders on the server', () => {
    const r = analyzeZones({
      'app/page.tsx': `import { C } from './c';\nexport default function P() { return <C />; }`,
      'app/c.tsx': uses('legal'),
    }, ROOT);
    expect(r.namespaces).toEqual({ root: [] });
  });

  it('treats everything imported from a client file as client code, through relative paths, barrels and index files', () => {
    const r = analyzeZones({
      'app/page.tsx': `import { View } from './view';\nexport default function P() { return <View />; }`,
      'app/view.tsx': client(`import { Inner } from '@/components/ui';\nexport function View() { return <Inner />; }`),
      'components/ui/index.ts': `export { Inner } from './inner';\nexport * from './other';`,
      'components/ui/inner.tsx': uses('quiz.editor'),
      'components/ui/other.tsx': uses('common'),
    }, ROOT);
    expect(r.namespaces).toEqual({ root: ['common', 'quiz'] });
  });

  it('follows dynamic imports and multi-line imports, and skips type-only imports', () => {
    const r = analyzeZones({
      'app/page.tsx': client([
        `import dynamic from 'next/dynamic';`,
        `import {\n  A,\n  type B,\n} from './a';`,
        `import type { T } from './types-only';`,
        `export type { U } from './types-only';`,
        `const Lazy = dynamic(() => import('./lazy'));`,
        `export default function P() { return <A />; }`,
      ].join('\n')),
      'app/a.tsx': uses('material'),
      'app/lazy.tsx': uses('scorm'),
      'app/types-only.tsx': uses('admin'),
    }, ROOT);
    expect(r.namespaces).toEqual({ root: ['material', 'scorm'] });
  });

  it('gives each page to its deepest zone and leaves out what an ancestor zone already sends', () => {
    const r = analyzeZones({
      'app/layout.tsx': `import { Shell } from '@/shell';\nexport default function L() { return <Shell />; }`,
      'shell.tsx': client(uses('common')),
      'app/login/page.tsx': client(uses('auth')),
      'app/admin/layout.tsx': `import { Nav } from '@/nav';\nexport default function L() { return <Nav />; }`,
      'nav.tsx': client(uses('nav')),
      'app/admin/users/page.tsx': client(`${uses('admin')}\nimport { Shell } from '@/shell';`),
      'app/admin/users/error.tsx': client(uses('errors')),
    }, { root: { dir: 'app' }, admin: { dir: 'app/admin' } });
    expect(r.namespaces).toEqual({ root: ['auth', 'common'], admin: ['admin', 'errors', 'nav'] });
  });

  it('does not confuse a sibling directory that shares a prefix with a zone', () => {
    const r = analyzeZones({
      'app/admin/page.tsx': client(uses('admin')),
      'app/administration/page.tsx': client(uses('legal')),
    }, { root: { dir: 'app' }, admin: { dir: 'app/admin' } });
    expect(r.namespaces).toEqual({ root: ['legal'], admin: ['admin'] });
  });

  it('reports a client component that calls useTranslations without a literal namespace', () => {
    const r = analyzeZones({
      'app/page.tsx': client(`import { useTranslations } from 'next-intl';\nexport default function P() { const t = useTranslations(); return t('a.b'); }`),
      'app/x/page.tsx': client(`import { useTranslations } from 'next-intl';\nexport default function P({ ns }: { ns: string }) { const t = useTranslations(ns); return t('b'); }`),
      'app/server/page.tsx': `import { useTranslations } from 'next-intl';\nexport default function P() { const t = useTranslations(); return t('a.b'); }`,
    }, ROOT);
    expect(r.violations).toEqual([
      'app/page.tsx: useTranslations() sin espacio de nombres literal',
      'app/x/page.tsx: useTranslations(ns) sin espacio de nombres literal',
    ]);
  });

  it('reports translations in global-error.tsx, which renders without any provider', () => {
    const r = analyzeZones({ 'app/global-error.tsx': client(uses('errors')) }, ROOT);
    expect(r.violations).toEqual(['app/global-error.tsx: usa traducciones (errors) y se pinta sin proveedor']);
    expect(r.namespaces).toEqual({ root: [] });
  });

  it('ignores test files and files outside a zone entry graph', () => {
    const r = analyzeZones({
      'app/page.tsx': 'export default function P() { return null; }',
      'app/page.test.tsx': client(uses('quiz')),
      'components/unused.tsx': client(uses('admin')),
    }, ROOT);
    expect(r.namespaces).toEqual({ root: [] });
  });
});
