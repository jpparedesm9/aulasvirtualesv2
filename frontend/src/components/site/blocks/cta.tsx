import type { CtaBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { Heading, Section, Shell, SiteLinkButton, TITLE_FONT, styleOf, text, type BlockContext, type HeadingLevel } from './shared';

// Llamada a la acción. Banda de marca a sangre (institucional, taller), panel de acento (cuaderno), panel de plano (laboratorio) o
// cierre centrado sobre fondo hundido (claustro). Sobre el color de marca el botón es el «fuerte» para no confundirse con el fondo.

export function Cta({ block, ctx, headingLevel }: { block: CtaBlock; ctx: BlockContext; headingLevel: HeadingLevel }) {
  const style = styleOf(ctx);
  const { title, text: body, button } = block.props;
  const titleClass = cn('text-[clamp(1.75rem,4.2cqi,3.25rem)] leading-[1.05] text-balance', TITLE_FONT[style]);

  if (style === 'campus') {
    return (
      <Section tone="sunken" shellClassName="flex flex-col items-center gap-7 text-center">
        <Heading level={headingLevel} className={cn(titleClass, 'max-w-[22ch] text-fg-primary')}>{text(ctx, title)}</Heading>
        <p className="max-w-[38rem] text-lg leading-relaxed text-fg-muted">{text(ctx, body)}</p>
        <SiteLinkButton button={button} ctx={ctx} size="lg" />
      </Section>
    );
  }

  if (style === 'aurora' || style === 'sunset') {
    return (
      <Section tone="accent" className={cn(style === 'sunset' && 'relative overflow-hidden')}
        shellClassName="flex flex-col items-start gap-8 @3xl:flex-row @3xl:items-center @3xl:justify-between">
        {style === 'sunset' ? <span aria-hidden className="absolute -right-16 -top-16 size-56 rounded-full bg-status-xp/80" /> : null}
        <div className="relative flex max-w-[44rem] flex-col gap-5">
          <Heading level={headingLevel} className={cn(titleClass, 'text-current')}>{text(ctx, title)}</Heading>
          <p className="text-lg leading-relaxed opacity-90">{text(ctx, body)}</p>
        </div>
        <SiteLinkButton button={button} ctx={ctx} size="lg" variant="strong" className="relative shrink-0" />
      </Section>
    );
  }

  return (
    <section className="py-11 @3xl:py-13">
      <Shell>
        <div className={cn('flex flex-col items-start gap-8 px-8 py-11 @3xl:flex-row @3xl:items-center @3xl:justify-between @3xl:px-12',
          style === 'aulas' ? 'rounded-[2rem] bg-accent text-fg-on-brand' : 'relative border border-border-default bg-bg-surface')}>
          <div className="flex max-w-[44rem] flex-col gap-5">
            <Heading level={headingLevel} className={cn(titleClass, style === 'aulas' ? 'text-current' : 'text-fg-primary')}>{text(ctx, title)}</Heading>
            <p className={cn('text-lg leading-relaxed', style === 'aulas' ? 'opacity-90' : 'text-fg-muted')}>{text(ctx, body)}</p>
          </div>
          <SiteLinkButton button={button} ctx={ctx} size="lg" variant={style === 'aulas' ? 'strong' : 'primary'} className="shrink-0" />
        </div>
      </Shell>
    </section>
  );
}
