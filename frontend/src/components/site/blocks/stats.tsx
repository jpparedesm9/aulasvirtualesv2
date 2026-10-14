import type { StatsBlock } from '@/lib/site/types';
import type { SiteStyle } from '@/lib/site/styles';
import { cn } from '@/lib/utils/cn';
import { Section, SectionHeader, TITLE_FONT, styleOf, text, type BlockContext, type SectionTone } from './shared';

// Cifras de la institución. Cada estilo las monta a su manera: filete lateral (cuaderno), banda de marca (institucional), filete superior
// centrado (claustro), celdas de plano (laboratorio) y fichas redondas (taller).

const TONE: Record<SiteStyle, SectionTone> = { aulas: 'plain', aurora: 'accent', campus: 'sunken', slate: 'plain', sunset: 'plain' };

const ITEM: Record<SiteStyle, string> = {
  aulas: 'border-s-2 border-accent ps-6',
  aurora: 'border-s border-white/35 ps-6',
  campus: 'items-center border-t-2 border-accent pt-6 text-center',
  slate: 'border border-border-default bg-bg-surface p-7',
  sunset: 'items-center rounded-2xl bg-bg-surface p-8 text-center shadow-sm',
};

const VALUE: Record<SiteStyle, string> = {
  aulas: 'text-fg-primary',
  aurora: 'text-current',
  campus: 'text-accent',
  slate: 'text-accent',
  sunset: 'text-accent',
};

const COLS: Record<number, string> = { 2: '@3xl:grid-cols-2', 3: '@3xl:grid-cols-3', 4: '@3xl:grid-cols-4' };

export function Stats({ block, ctx }: { block: StatsBlock; ctx: BlockContext }) {
  const style = styleOf(ctx);
  const onColor = TONE[style] === 'accent';
  return (
    <Section tone={TONE[style]}>
      <SectionHeader ctx={ctx} title={block.props.title} onColor={onColor} />
      <ul className={cn('grid grid-cols-2 gap-8', style === 'slate' && 'gap-0 @md:gap-0 [&>li+li]:-ms-px', COLS[block.props.items.length])}>
        {block.props.items.map((item, i) => (
          <li key={i} className={cn('flex flex-col gap-3', ITEM[style])}>
            <span className={cn('text-[clamp(2.5rem,5.4cqi,3.75rem)] leading-none tabular-nums', TITLE_FONT[style], VALUE[style])}>{text(ctx, item.value)}</span>
            <span className={cn('text-base', onColor ? 'text-current opacity-85' : 'text-fg-muted')}>{text(ctx, item.label)}</span>
          </li>
        ))}
      </ul>
    </Section>
  );
}
