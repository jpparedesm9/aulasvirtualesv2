import type { ReactNode } from 'react';
import type { HeroBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { ALIGN_CLASS, ALIGN_ITEMS, Heading, MEDIA_SHAPE, Shell, SiteLinkButton, SiteMedia, TITLE_FONT, styleOf, text, type BlockContext, type HeadingLevel } from './shared';

// El héroe es lo que distingue a cada tema: misma información (título, subtítulo, botones, imagen), composición propia.
//  aulas  · cuaderno: titular serif enorme a la izquierda, imagen en hoja con una hoja de acento desplazada detrás.
//  aurora · institucional: banda a sangre con la imagen de fondo, velo oscuro y el texto en blanco abajo a la izquierda.
//  campus · claustro: texto centrado con filete y la imagen debajo, en un gran arco.
//  slate  · laboratorio: retícula técnica de fondo, titular compacto y la imagen en un marco de plano.
//  sunset · taller: banda de color suave, titular redondo y la imagen recortada en gota con un sol encima.
// Sin imagen, el arte del tema ocupa su lugar: la portada nunca queda con un hueco.

const BUTTON_ROW: Record<'left' | 'center' | 'right', string> = { left: 'justify-start', center: 'justify-center', right: 'justify-end' };

export function Hero({ block, ctx, headingLevel, priority = false }: { block: HeroBlock; ctx: BlockContext; headingLevel: HeadingLevel; priority?: boolean }) {
  const style = styleOf(ctx);
  const { title, subtitle, backgroundImage, align = 'left', primaryButton, secondaryButton } = block.props;
  const media = <SiteMedia ctx={ctx} image={backgroundImage} seed={block.id} eager={priority} />;
  const subtitleText = text(ctx, subtitle);

  const buttons = (onMedia: boolean) => primaryButton || secondaryButton ? (
    <div className={cn('flex flex-wrap gap-5', BUTTON_ROW[align])}>
      {primaryButton ? <SiteLinkButton button={primaryButton} ctx={ctx} size="lg" /> : null}
      {secondaryButton ? (
        <SiteLinkButton button={secondaryButton} ctx={ctx} variant="secondary" size="lg"
          className={onMedia ? 'bg-white/10 text-white ring-white/50 hover:bg-white/20' : undefined} />
      ) : null}
    </div>
  ) : null;

  const copy = ({ size, onMedia = false, className }: { size: string; onMedia?: boolean; className?: string }): ReactNode => (
    <div className={cn('flex flex-col gap-7', ALIGN_ITEMS[align], ALIGN_CLASS[align], className)}>
      <Heading level={headingLevel} className={cn(size, 'max-w-[18ch] text-balance', onMedia ? 'text-white' : 'text-fg-primary', TITLE_FONT[style])}>{text(ctx, title)}</Heading>
      {subtitleText ? <p className={cn('max-w-[38rem] text-lg leading-relaxed @md:text-xl', onMedia ? 'text-white/85' : 'text-fg-muted')}>{subtitleText}</p> : null}
      {buttons(onMedia)}
    </div>
  );

  // Centrado: el texto arriba y la imagen debajo, a lo ancho (en todos los estilos de dos columnas).
  const stacked = align === 'center';

  switch (style) {
    case 'aurora':
      return (
        <section data-hero={style} className="relative isolate overflow-hidden bg-fill-strong">
          <div className="absolute inset-0 -z-20">{media}</div>
          <div aria-hidden className="absolute inset-0 -z-10 bg-linear-to-r from-black/80 via-black/55 to-black/15" />
          <div aria-hidden className="absolute inset-x-0 bottom-0 -z-10 h-1/2 bg-linear-to-t from-black/50 to-transparent" />
          <Shell className="flex min-h-[34rem] flex-col justify-end py-12 @3xl:min-h-[40rem] @3xl:py-13">
            {copy({ size: 'text-[clamp(2.5rem,6.6cqi,4.75rem)] leading-[1.02]', onMedia: true, className: cn(align === 'center' && 'mx-auto', align === 'right' && 'ms-auto') })}
          </Shell>
        </section>
      );

    case 'campus':
      return (
        <section data-hero={style} className="overflow-hidden">
          <Shell className="flex flex-col pt-12 @3xl:pt-13">
            <span aria-hidden className={cn('mb-8 flex items-center gap-5 text-accent', BUTTON_ROW[align])}>
              <span className="h-px w-12 bg-current" /><span className="size-3 rotate-45 border-2 border-current" /><span className="h-px w-12 bg-current" />
            </span>
            {copy({ size: 'text-[clamp(2.5rem,6cqi,4.5rem)] leading-[1.08]', className: cn(align === 'center' && 'mx-auto') })}
          </Shell>
          <Shell className="pb-11 pt-11 @3xl:pb-13">
            <div className={cn('aspect-[4/3] overflow-hidden @3xl:aspect-[21/9]', MEDIA_SHAPE.campus)}>{media}</div>
          </Shell>
        </section>
      );

    case 'slate':
      return (
        <section data-hero={style} className="relative isolate overflow-hidden border-b border-border-subtle">
          <div aria-hidden className="absolute inset-0 -z-10 bg-[linear-gradient(var(--border-subtle)_1px,transparent_1px),linear-gradient(90deg,var(--border-subtle)_1px,transparent_1px)] bg-[size:48px_48px] [mask-image:radial-gradient(ellipse_at_top_left,black_20%,transparent_75%)]" />
          <Shell className={cn('grid items-center gap-11 py-12 @3xl:py-13', !stacked && '@3xl:grid-cols-[1.2fr_1fr]')}>
            {copy({ size: 'text-[clamp(2.5rem,6.4cqi,4.75rem)] leading-[1.0]', className: cn(stacked && 'mx-auto') })}
            <div className={cn('relative', stacked ? 'aspect-[16/7]' : 'aspect-square')}>
              <div className={cn('size-full overflow-hidden', MEDIA_SHAPE.slate)}>{media}</div>
              <span aria-hidden className="absolute -left-3 -top-3 size-6 border-l-2 border-t-2 border-accent" />
              <span aria-hidden className="absolute -bottom-3 -right-3 size-6 border-b-2 border-r-2 border-accent" />
            </div>
          </Shell>
        </section>
      );

    case 'sunset':
      return (
        <section data-hero={style} className="relative overflow-hidden bg-accent-soft">
          <Shell className={cn('grid items-center gap-11 py-12 @3xl:py-13', !stacked && '@3xl:grid-cols-[1.1fr_1fr]')}>
            {copy({ size: 'text-[clamp(2.5rem,6.6cqi,4.75rem)] leading-[1.02]', className: cn(stacked && 'mx-auto') })}
            <div className={cn('relative mx-auto w-full', stacked ? 'max-w-[44rem]' : 'max-w-[30rem]')}>
              <span aria-hidden className="absolute -right-2 -top-4 z-10 size-16 rounded-full bg-status-xp @3xl:size-20" />
              <span aria-hidden className="absolute -bottom-3 left-6 z-10 size-7 rounded-full bg-accent" />
              <div className={cn('overflow-hidden', stacked ? 'aspect-[16/9] rounded-[3rem]' : cn('aspect-square', MEDIA_SHAPE.sunset))}>{media}</div>
            </div>
          </Shell>
        </section>
      );

    case 'aulas':
      return (
        <section data-hero={style} className="overflow-hidden">
          <Shell className={cn('grid items-center gap-11 py-12 @3xl:py-13', !stacked && '@3xl:grid-cols-[1.15fr_1fr]')}>
            {copy({ size: 'text-[clamp(2.75rem,7.2cqi,5.5rem)] leading-[0.98]', className: cn(stacked && 'mx-auto') })}
            <div className={cn('relative me-5 mb-5', stacked ? 'aspect-[16/7]' : 'aspect-[4/5]')}>
              <div aria-hidden className={cn('absolute inset-0 translate-x-5 translate-y-5 bg-accent', MEDIA_SHAPE.aulas)} />
              <div className={cn('relative size-full overflow-hidden ring-1 ring-border-subtle', MEDIA_SHAPE.aulas)}>{media}</div>
            </div>
          </Shell>
        </section>
      );
  }
}
