import { useTranslations } from 'next-intl';
import { Link } from '@/components/ui/link';
import type { LoginCardBlock } from '@/lib/site/types';
import { text, type BlockContext } from './shared';

// El inquilino no tiene ruta de registro propia (`/register` es solo de la plataforma), así que la tarjeta ofrece
// únicamente el ingreso; `registrationOpen` se acepta por si más adelante se añade un alta de cuenta en el inquilino.
export function LoginCard({ block, ctx, signedIn }: { block: LoginCardBlock; ctx: BlockContext; signedIn: boolean; registrationOpen: boolean }) {
  const t = useTranslations('site.loginCard');
  if (signedIn) return null;
  const title = block.props.title ? text(ctx, block.props.title) : '';
  return (
    <section className="flex flex-col items-start gap-6 rounded-xl bg-bg-surface px-6 py-8 ring-1 ring-inset ring-border-subtle @md:px-10">
      <h2 className="text-xl font-semibold tracking-tight text-fg-primary">{title || t('title')}</h2>
      <Link href="/login" variant="button" buttonVariant="primary" size="lg">{t('signIn')}</Link>
    </section>
  );
}
