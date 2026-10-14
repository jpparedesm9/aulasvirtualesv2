import type { ProgramsBlock } from '@/lib/site/types';
import type { SiteStyle } from '@/lib/site/styles';
import { cn } from '@/lib/utils/cn';
import { MEDIA_SHAPE, Section, SectionHeader, SiteLinkButton, SiteMedia, TITLE_FONT, styleOf, text, type BlockContext } from './shared';

// Programas o áreas de estudio: no dependen de cursos reales (una institución recién creada aún no tiene), y sin imagen llevan el arte del tema.

const CARD: Record<SiteStyle, string> = {
  aulas: 'gap-5',
  aurora: 'overflow-hidden rounded-lg bg-bg-surface shadow-md ring-1 ring-border-subtle',
  campus: 'items-center gap-5 text-center',
  slate: 'gap-0 border border-border-default bg-bg-surface',
  sunset: 'gap-5 rounded-[2rem] bg-bg-surface p-5 shadow-sm',
};

const BODY: Record<SiteStyle, string> = { aulas: '', aurora: 'p-7', campus: 'items-center', slate: 'p-7', sunset: 'px-3 pb-4' };

const FRAME: Record<SiteStyle, string> = {
  aulas: MEDIA_SHAPE.aulas,
  aurora: '',
  campus: MEDIA_SHAPE.campus,
  slate: 'border-b border-border-default',
  sunset: 'rounded-[1.5rem]',
};

const TAG: Record<SiteStyle, string> = {
  aulas: 'rounded-full bg-accent-soft px-5 py-2 text-fg-link',
  aurora: 'rounded-sm bg-accent px-4 py-1 text-fg-on-brand',
  campus: 'border-b border-accent pb-1 text-fg-link',
  slate: 'rounded-sm border border-accent/50 px-4 py-1 text-fg-link',
  sunset: 'rounded-full bg-status-xp-soft px-5 py-2 text-status-xp-fg',
};

const COLS: Record<number, string> = { 1: '', 2: '@3xl:grid-cols-2', 3: '@3xl:grid-cols-3', 4: '@3xl:grid-cols-2 @5xl:grid-cols-4' };

export function Programs({ block, ctx }: { block: ProgramsBlock; ctx: BlockContext }) {
  const style = styleOf(ctx);
  const { title, text: intro, items } = block.props;
  const cols = COLS[items.length] ?? '@3xl:grid-cols-3';
  return (
    <Section tone={style === 'aurora' || style === 'sunset' ? 'sunken' : 'plain'}>
      <SectionHeader ctx={ctx} title={title} intro={intro} />
      <ul className={cn('grid grid-cols-1 gap-9 @md:grid-cols-2', cols, items.length === 1 && '@md:grid-cols-1 max-w-[36rem]')}>
        {items.map((item, i) => {
          const tag = text(ctx, item.tag);
          return (
            <li key={i} className={cn('flex flex-col', CARD[style])}>
              <div className={cn('aspect-[4/3] w-full overflow-hidden', FRAME[style])}>
                <SiteMedia ctx={ctx} image={item.image} seed={`${block.id}:${i}`} />
              </div>
              <div className={cn('flex flex-1 flex-col items-start gap-4', BODY[style])}>
                {tag ? <span className={cn('text-xs font-semibold', TAG[style])}>{tag}</span> : null}
                <h3 className={cn('text-xl leading-snug text-fg-primary @md:text-2xl', TITLE_FONT[style])}>{text(ctx, item.title)}</h3>
                <p className="text-base leading-relaxed text-fg-muted">{text(ctx, item.text)}</p>
                {item.link ? <SiteLinkButton button={item.link} ctx={ctx} asButton={false} className="mt-auto pt-2" /> : null}
              </div>
            </li>
          );
        })}
      </ul>
    </Section>
  );
}
