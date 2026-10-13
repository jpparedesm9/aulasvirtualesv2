import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { AuthNavigation } from './auth-navigation';
import { Brand } from './brand';

const WIDTH = { md: 'max-w-md', xl: 'max-w-xl' } as const;

/** `homeHref`: a dónde lleva la marca (por defecto `/`, la portada de la institución o de la plataforma). */
interface AuthLayoutProps { brand: { name: string; logoUrl?: string | null }; homeHref?: string; title: ReactNode; subtitle?: ReactNode; footer?: ReactNode; width?: keyof typeof WIDTH; children: ReactNode }

export function AuthLayout(props: AuthLayoutProps) {
  return <AuthNavigation><AuthLayoutContent {...props} /></AuthNavigation>;
}

function AuthLayoutContent({ brand, homeHref = '/', title, subtitle, footer, width = 'md', children }: AuthLayoutProps) {
  const t = useTranslations('common');
  return (
    <main className="flex min-h-dvh items-center justify-center bg-bg-app p-6">
      <div className={`w-full ${WIDTH[width]}`}>
        <div className="mb-8 flex justify-center"><Brand name={brand.name} logoUrl={brand.logoUrl} size={40} href={homeHref} title={t('goHome')} /></div>
        <section className="rounded-2xl bg-bg-surface p-9 shadow-sm ring-1 ring-inset ring-border-subtle">
          <h1 className="text-xl font-semibold tracking-tight text-fg-primary">{title}</h1>
          {subtitle ? <p className="mt-2 text-sm text-fg-muted">{subtitle}</p> : null}
          <div className="mt-8">{children}</div>
        </section>
        {footer ? <div className="mt-6 text-center text-sm text-fg-muted">{footer}</div> : null}
      </div>
    </main>
  );
}
