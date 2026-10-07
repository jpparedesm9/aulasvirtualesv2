import type { NextConfig } from 'next';
import createNextIntlPlugin from 'next-intl/plugin';
import { initOpenNextCloudflareForDev } from '@opennextjs/cloudflare';

// Emula los bindings de Cloudflare solo con `next dev`. En `next build` arrancaría `workerd` (binario glibc), que no
// existe en node:alpine (musl) y rompe el build de la imagen Docker; el build de Cloudflare no lo necesita.
if (process.env.NODE_ENV === 'development') initOpenNextCloudflareForDev();

const withNextIntl = createNextIntlPlugin('./src/i18n/request.ts');

const nextConfig: NextConfig = {
  output: 'standalone',
  reactStrictMode: true,
  poweredByHeader: false,
  images: { unoptimized: true },
};

export default withNextIntl(nextConfig);
