import nextConfig from 'eslint-config-next';
import nodePlugin from 'eslint-plugin-n';

const NODE_BUILTINS = ['fs', 'fs/promises', 'path', 'crypto', 'os', 'child_process', 'stream', 'net', 'tls', 'http', 'https', 'zlib', 'worker_threads'];
const restricted = NODE_BUILTINS.flatMap((m) => [
  { name: m, message: 'Solo Web APIs en el servidor del frontend (compatibilidad Cloudflare).' },
  { name: `node:${m}`, message: 'Solo Web APIs en el servidor del frontend (compatibilidad Cloudflare).' },
]);

export default [
  ...nextConfig,
  {
    files: ['src/**/*.{ts,tsx}'],
    plugins: { n: nodePlugin },
    rules: {
      'no-restricted-imports': ['error', { paths: restricted }],
      'no-restricted-syntax': [
        'error',
        { selector: "JSXAttribute[name.name='className'] Literal[value=/#[0-9a-fA-F]{3,8}\\b/]", message: 'Color hex literal: usa un token (bg-accent, text-fg-muted…).' },
        { selector: "JSXAttribute[name.name='className'] Literal[value=/\\b\\d+px\\b/]", message: 'px literal: usa la escala (p-6, gap-4, w-[var(--sidebar-width)]…).' },
      ],
      '@next/next/no-img-element': 'off',
    },
  },
  { files: ['src/lib/theme/**', 'src/styles/**'], rules: { 'no-restricted-syntax': 'off' } },
  { ignores: ['.next/**', '.open-next/**', 'node_modules/**', 'playwright-report/**', 'test-results/**'] },
];
