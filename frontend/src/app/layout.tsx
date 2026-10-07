import type { ReactNode } from 'react';
import '@/styles/tailwind.css';
import { fontClassNames } from '@/lib/fonts';

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="es" className={fontClassNames}>
      <body>{children}</body>
    </html>
  );
}
