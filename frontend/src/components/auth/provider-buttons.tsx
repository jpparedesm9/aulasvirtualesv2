import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { LeavingLink } from '@/components/app/leaving-link';
import { Alert, buttonVariants } from '@/components/ui';
import { safeNext } from '@/lib/auth/safe-next';
import { cn } from '@/lib/utils/cn';
import { GoogleLogo, MicrosoftLogo } from './provider-logos';

const PROVIDERS = { google: GoogleLogo, microsoft: MicrosoftLogo } as const;
type Provider = keyof typeof PROVIDERS;
const ERRORS = ['not_registered', 'suspended', 'pending', 'no_seats', 'linked_elsewhere', 'domain_not_allowed', 'cancelled', 'not_enabled', 'failed'] as const;

const isProvider = (m: string): m is Provider => m in PROVIDERS;

/**
 * «Entrar con Google/Microsoft» para los métodos que la institución tiene activos, seguidos del separador «o».
 * Son enlaces normales (navegación completa al BFF, que redirige al proveedor): no formularios ni `next/link`, que precargaría la ruta.
 */
export function ProviderButtons({ methods, next }: { methods: readonly string[]; next: string }) {
  const t = useTranslations('auth');
  const providers = methods.filter(isProvider);
  if (providers.length === 0) return null;
  const query = encodeURIComponent(safeNext(next));
  return (
    <div className="mb-7 grid gap-5">
      {providers.map((p) => {
        const Logo = PROVIDERS[p];
        return (
          <LeavingLink key={p} href={`/bff/sso/start/${p}?next=${query}`} className={cn(buttonVariants({ variant: 'secondary', size: 'lg' }), 'w-full')}>
            <Logo />{t(p === 'google' ? 'signInGoogle' : 'signInMicrosoft')}
          </LeavingLink>
        );
      })}
      <div aria-hidden className="flex items-center gap-5 text-sm text-fg-muted">
        <span className="h-px flex-1 bg-border-subtle" />{t('or')}<span className="h-px flex-1 bg-border-subtle" />
      </div>
    </div>
  );
}

/** Aviso del `sso_error` con el que el regreso del proveedor vuelve al acceso; un código desconocido cuenta como `failed`. */
export function SsoErrorAlert({ code, institution }: { code: string | undefined; institution: ReactNode }) {
  const t = useTranslations('auth.ssoError');
  if (!code) return null;
  const known = (ERRORS as readonly string[]).includes(code) ? code : 'failed';
  return <Alert tone="danger" className="mb-7">{t(known, { institution: String(institution) })}</Alert>;
}
