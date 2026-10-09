import type { HeroBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { ALIGN_CLASS, ALIGN_ITEMS, Heading, SiteImg, SiteLinkButton, assetUrl, text, type BlockContext, type HeadingLevel } from './shared';

export function Hero({ block, ctx, headingLevel, priority = false }: { block: HeroBlock; ctx: BlockContext; headingLevel: HeadingLevel; priority?: boolean }) {
  const { title, subtitle, backgroundImage, align = 'left', primaryButton, secondaryButton } = block.props;
  const hasBackground = backgroundImage !== undefined && assetUrl(ctx, backgroundImage) !== null;
  return (
    <section className={cn('relative isolate overflow-hidden rounded-xl bg-bg-sunken px-6 py-10 @md:px-10 @md:py-13', ALIGN_CLASS[align])}>
      {hasBackground ? (
        <>
          <SiteImg image={backgroundImage} ctx={ctx} className="absolute inset-0 -z-20 size-full object-cover" eager={priority} />
          <div aria-hidden className="absolute inset-0 -z-10 bg-bg-app/90" />
        </>
      ) : null}
      <div className={cn('flex flex-col gap-6', ALIGN_ITEMS[align])}>
        <Heading level={headingLevel} className="text-stat font-semibold leading-tight tracking-tighter text-fg-primary @md:text-display">{text(ctx, title)}</Heading>
        <p className={cn('max-w-prose text-base @md:text-lg', hasBackground ? 'text-fg-primary' : 'text-fg-muted')}>{text(ctx, subtitle)}</p>
        {primaryButton || secondaryButton ? (
          <div className={cn('flex flex-wrap gap-5', align === 'center' && 'justify-center', align === 'right' && 'justify-end')}>
            {primaryButton ? <SiteLinkButton button={primaryButton} ctx={ctx} size="lg" /> : null}
            {secondaryButton ? <SiteLinkButton button={secondaryButton} ctx={ctx} variant="secondary" size="lg" /> : null}
          </div>
        ) : null}
      </div>
    </section>
  );
}
