import { Markdown } from '@/lib/site/markdown';
import type { SplitBlock } from '@/lib/site/types';
import type { SiteStyle } from '@/lib/site/styles';
import { cn } from '@/lib/utils/cn';
import { MEDIA_SHAPE, Section, SiteLinkButton, SiteMedia, TITLE_FONT, styleOf, text, type BlockContext } from './shared';

// Texto con imagen a un lado («quiénes somos», metodología...). En pantallas estrechas la imagen va siempre debajo del texto.

const RATIO: Record<SiteStyle, string> = { aulas: 'aspect-[5/4]', aurora: 'aspect-[4/3]', campus: 'aspect-[4/5]', slate: 'aspect-[4/3]', sunset: 'aspect-square' };

export function Split({ block, ctx }: { block: SplitBlock; ctx: BlockContext }) {
  const style = styleOf(ctx);
  const { title, markdown, image, imageSide = 'end', button } = block.props;
  return (
    <Section>
      <div className="grid items-center gap-11 @3xl:grid-cols-2 @3xl:gap-13">
        <div className="flex flex-col items-start gap-7">
          <h2 className={cn('text-[clamp(1.75rem,3.8cqi,3rem)] leading-[1.08] text-fg-primary', TITLE_FONT[style])}>{text(ctx, title)}</h2>
          <Markdown source={markdown} locale={ctx.locale} fallbackLocale={ctx.defaultLocale} className="max-w-[38rem] text-lg leading-relaxed text-fg-default" />
          {button ? <SiteLinkButton button={button} ctx={ctx} size="lg" variant={style === 'aulas' || style === 'campus' ? 'strong' : 'primary'} /> : null}
        </div>
        <div className={cn('relative w-full', imageSide === 'start' && '@3xl:order-first', style === 'campus' && 'mx-auto max-w-[26rem]')}>
          {style === 'aulas' ? <div aria-hidden className={cn('absolute inset-0 -translate-x-5 translate-y-5 bg-accent-soft-hover', MEDIA_SHAPE.aulas)} /> : null}
          <div className={cn('relative overflow-hidden', RATIO[style], MEDIA_SHAPE[style])}>
            <SiteMedia ctx={ctx} image={image} seed={block.id} />
          </div>
        </div>
      </div>
    </Section>
  );
}
