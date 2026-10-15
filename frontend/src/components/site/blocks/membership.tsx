import { useTranslations } from 'next-intl';
import { Link } from '@/components/ui/link';
import { formatUsd } from '@/lib/billing/money';
import type { PublicMembership } from '@/lib/membership/types';
import type { MembershipBlock as MembershipBlockType } from '@/lib/site/types';
import { Section, text, type BlockContext } from './shared';

/**
 * Tarjeta de la membresía: título (del bloque, de la oferta o el genérico), precio mensual o «Gratis», beneficios (uno por línea) y el
 * botón a /unirse. `membership` indefinido = editor: textos de ejemplo. El renderizador no lo monta con la venta cerrada ni con sesión.
 */
export function MembershipBlock({ block, ctx, membership }: { block: MembershipBlockType; ctx: BlockContext; membership: PublicMembership | undefined }) {
  const t = useTranslations('site.membership');
  const title = (block.props.title ? text(ctx, block.props.title) : '') || membership?.title || t('title');
  const price = !membership ? t('previewPrice') : membership.priceCents === 0 ? t('free') : t('perMonth', { price: formatUsd(membership.priceCents, ctx.locale) });
  const benefits = (membership ? membership.benefits ?? '' : t('previewBenefits')).split('\n').map((l) => l.trim()).filter(Boolean);
  return (
    <Section>
      <div className="mx-auto flex max-w-[40rem] flex-col items-center gap-6 rounded-xl bg-bg-surface px-8 py-10 text-center ring-1 ring-inset ring-border-subtle">
        <h2 className="text-2xl font-semibold tracking-tight text-fg-primary">{title}</h2>
        <p className="ds-numeral text-3xl font-semibold text-fg-primary">{price}</p>
        {benefits.length > 0 ? (
          <ul aria-label={t('benefits')} className="grid gap-2 text-sm text-fg-default">
            {benefits.map((b, i) => <li key={`${i}-${b}`}>{b}</li>)}
          </ul>
        ) : null}
        <Link href="/unirse" variant="button" buttonVariant="primary" size="lg">{t('join')}</Link>
      </div>
    </Section>
  );
}
