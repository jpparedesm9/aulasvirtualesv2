import { useTranslations } from 'next-intl';
import { Link } from '@/components/ui/link';
import type { LoginCardBlock } from '@/lib/site/types';
import { Section, text, type BlockContext } from './shared';

// Ingreso y, con la venta de membresías abierta (`registrationOpen`), el alta pública en /unirse (cobros B).
export function LoginCard({ block, ctx, signedIn, registrationOpen }: { block: LoginCardBlock; ctx: BlockContext; signedIn: boolean; registrationOpen: boolean }) {
  const t = useTranslations('site.loginCard');
  if (signedIn) return null;
  const title = block.props.title ? text(ctx, block.props.title) : '';
  return (
    <Section>
      <div className="flex flex-col items-start gap-6 rounded-xl bg-bg-surface px-8 py-9 ring-1 ring-inset ring-border-subtle @md:flex-row @md:items-center @md:justify-between @md:px-10">
        <h2 className="text-2xl font-semibold tracking-tight text-fg-primary">{title || t('title')}</h2>
        <div className="flex flex-wrap items-center gap-4">
          {registrationOpen ? <Link href="/unirse" variant="button" buttonVariant="secondary" size="lg">{t('join')}</Link> : null}
          <Link href="/login" variant="button" buttonVariant="primary" size="lg">{t('signIn')}</Link>
        </div>
      </div>
    </Section>
  );
}
