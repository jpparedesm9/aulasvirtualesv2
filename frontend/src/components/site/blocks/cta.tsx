import type { CtaBlock } from '@/lib/site/types';
import { Heading, SiteLinkButton, text, type BlockContext, type HeadingLevel } from './shared';

export function Cta({ block, ctx, headingLevel }: { block: CtaBlock; ctx: BlockContext; headingLevel: HeadingLevel }) {
  const { title, text: body, button } = block.props;
  return (
    <section className="flex flex-col items-start gap-6 rounded-xl bg-accent-soft px-6 py-8 @md:flex-row @md:items-center @md:justify-between @md:px-10">
      <div className="flex flex-col gap-3">
        <Heading level={headingLevel} className="text-xl font-semibold tracking-tight text-fg-primary">{text(ctx, title)}</Heading>
        <p className="max-w-prose text-base text-fg-default">{text(ctx, body)}</p>
      </div>
      <SiteLinkButton button={button} ctx={ctx} size="lg" className="shrink-0" />
    </section>
  );
}
