import nextConfig from 'eslint-config-next';
import nodePlugin from 'eslint-plugin-n';

const MESSAGE = 'Solo Web APIs en el servidor del frontend (compatibilidad Cloudflare).';
const LINK_MESSAGE = 'Usa AppLink (@/components/ui/app-link): con el ahorro de datos no precarga.';
const NODE_BUILTINS = [
  'fs', 'fs/promises', 'path', 'crypto', 'os', 'child_process', 'stream', 'net', 'tls', 'http', 'https', 'zlib', 'worker_threads',
  'buffer', 'util', 'vm', 'url', 'events', 'assert', 'readline',
];
const restrictedPaths = NODE_BUILTINS.map((name) => ({ name, message: MESSAGE }));

const HEX = '/#[0-9a-fA-F]{3,8}\\b/';
const PX = '/\\b\\d+px\\b/';
const HEX_MESSAGE = 'Color hex literal: usa un token (bg-accent, text-fg-muted…).';
const PX_MESSAGE = 'px literal: usa la escala (p-6, gap-4, w-[var(--sidebar-width)]…).';
// Cubre className y style, tanto en literales como en plantillas (TemplateElement: se evalúa value.raw).
const styleSelectors = ['className', 'style'].flatMap((attr) => [
  { selector: `JSXAttribute[name.name='${attr}'] Literal[value=${HEX}]`, message: HEX_MESSAGE },
  { selector: `JSXAttribute[name.name='${attr}'] TemplateElement[value.raw=${HEX}]`, message: HEX_MESSAGE },
  { selector: `JSXAttribute[name.name='${attr}'] Literal[value=${PX}]`, message: PX_MESSAGE },
  { selector: `JSXAttribute[name.name='${attr}'] TemplateElement[value.raw=${PX}]`, message: PX_MESSAGE },
]);

const config = [
  ...nextConfig,
  {
    files: ['src/**/*.{ts,tsx}'],
    plugins: { n: nodePlugin },
    rules: {
      'no-restricted-imports': ['error', { paths: restrictedPaths, patterns: [{ group: ['node:*'], message: MESSAGE }] }],
      'no-restricted-syntax': ['error', ...styleSelectors],
      '@next/next/no-img-element': 'off',
    },
  },
  {
    // Los enlaces del inquilino usan AppLink (sin precarga con el ahorro de datos); se conserva la regla de los módulos de Node.
    files: ['src/app/tenant/**/*.{ts,tsx}', 'src/components/**/*.{ts,tsx}'],
    ignores: ['src/components/ui/app-link.tsx', 'src/components/app/data-saver.tsx'], // data-saver.tsx aloja la implementación de AppLink
    rules: {
      'no-restricted-imports': ['error', {
        paths: [...restrictedPaths, { name: 'next/link', importNames: ['default'], message: LINK_MESSAGE }],
        patterns: [{ group: ['node:*'], message: MESSAGE }],
      }],
    },
  },
  { files: ['src/lib/theme/**', 'src/styles/**'], rules: { 'no-restricted-syntax': 'off' } },
  { ignores: ['.next/**', '.open-next/**', 'node_modules/**', 'playwright-report/**', 'test-results/**'] },
];

export default config;
