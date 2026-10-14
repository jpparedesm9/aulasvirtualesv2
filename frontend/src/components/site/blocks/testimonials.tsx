import type { TestimonialsBlock } from '@/lib/site/types';
import type { SiteStyle } from '@/lib/site/styles';
import { cn } from '@/lib/utils/cn';
import { Section, SectionHeader, TITLE_FONT, styleOf, text, type BlockContext } from './shared';

// Testimonios: cita, nombre y rol. Las iniciales sustituyen a la foto (el bloque no admite imágenes de personas).

const CARD: Record<SiteStyle, string> = {
  aulas: 'border-t-2 border-fg-primary pt-7',
  aurora: 'rounded-lg bg-bg-surface p-8 shadow-sm ring-1 ring-border-subtle',
  campus: 'items-center text-center',
  slate: 'border border-border-default bg-bg-surface p-8',
  sunset: 'rounded-[2rem] rounded-bl-md bg-bg-surface p-8 shadow-sm',
};

const QUOTE: Record<SiteStyle, string> = {
  aulas: 'font-serif text-xl leading-relaxed text-fg-primary',
  aurora: 'text-lg leading-relaxed text-fg-default',
  campus: 'font-serif text-xl italic leading-relaxed text-fg-primary',
  slate: 'text-lg leading-relaxed text-fg-default',
  sunset: 'text-lg font-medium leading-relaxed text-fg-default',
};

const COLS: Record<number, string> = { 1: '@3xl:grid-cols-1 max-w-[44rem] mx-auto', 2: '@3xl:grid-cols-2', 4: '@3xl:grid-cols-2' };

function initials(name: string): string {
  return name.split(/\s+/).filter(Boolean).slice(0, 2).map((w) => Array.from(w)[0]!.toUpperCase()).join('');
}

export function Testimonials({ block, ctx }: { block: TestimonialsBlock; ctx: BlockContext }) {
  const style = styleOf(ctx);
  const { title, items } = block.props;
  return (
    <Section tone={style === 'aulas' || style === 'campus' ? 'plain' : 'sunken'}>
      <SectionHeader ctx={ctx} title={title} />
      <ul className={cn('grid grid-cols-1 gap-9', COLS[items.length] ?? '@3xl:grid-cols-3')}>
        {items.map((item, i) => {
          const name = text(ctx, item.name);
          const role = text(ctx, item.role);
          return (
            <li key={i} className="flex">
              <figure className={cn('flex w-full flex-col gap-7', CARD[style])}>
                <span aria-hidden className={cn('-mb-5 text-6xl leading-none text-accent', TITLE_FONT[style], style === 'aulas' || style === 'campus' ? 'font-serif' : '')}>“</span>
                <blockquote className={QUOTE[style]}><p>{text(ctx, item.quote)}</p></blockquote>
                <figcaption className={cn('mt-auto flex items-center gap-5', style === 'campus' && 'flex-col gap-4')}>
                  <span aria-hidden className={cn('inline-flex size-avatar-lg shrink-0 items-center justify-center text-sm font-semibold', style === 'slate' ? 'rounded-sm bg-accent-soft text-fg-link' : 'rounded-full bg-accent text-fg-on-brand')}>{initials(name)}</span>
                  <span className="flex flex-col">
                    <span className="font-semibold text-fg-primary">{name}</span>
                    {role ? <span className="text-sm text-fg-muted">{role}</span> : null}
                  </span>
                </figcaption>
              </figure>
            </li>
          );
        })}
      </ul>
    </Section>
  );
}
