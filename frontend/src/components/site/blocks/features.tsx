import { Award, BookOpen, Calendar, CheckCircle2, Clock, FileText, Globe, GraduationCap, Heart, Laptop, Lightbulb, MessageCircle, ShieldCheck, Star, Users, Video, type LucideIcon } from 'lucide-react';
import type { FeaturesBlock, SiteIcon } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { Section, TITLE_FONT, styleOf, text, type BlockContext } from './shared';

// Catálogo cerrado (SITE_ICONS): importaciones con nombre, nunca el conjunto completo de lucide.
export const ICONS: Record<SiteIcon, LucideIcon> = {
  'book-open': BookOpen, users: Users, award: Award, clock: Clock, 'shield-check': ShieldCheck, video: Video,
  'message-circle': MessageCircle, globe: Globe, laptop: Laptop, calendar: Calendar, star: Star, heart: Heart,
  lightbulb: Lightbulb, 'graduation-cap': GraduationCap, 'file-text': FileText, 'check-circle': CheckCircle2,
};

const COLUMNS: Record<number, string> = { 2: '@md:grid-cols-2', 3: '@md:grid-cols-3', 4: '@md:grid-cols-2 @4xl:grid-cols-4' };

/** Forma del icono en cada estilo. */
const ICON_SHAPE = { aulas: 'rounded-full bg-accent text-fg-on-brand', aurora: 'rounded-md bg-accent-soft text-fg-link', campus: 'rounded-t-full rounded-b-sm bg-accent-soft text-fg-link', slate: 'rounded-sm border border-accent/60 text-accent', sunset: 'rounded-2xl bg-status-xp-soft text-status-xp-fg' } as const;

export function Features({ block, ctx }: { block: FeaturesBlock; ctx: BlockContext }) {
  const { columns } = block.props;
  const style = styleOf(ctx);
  return (
    <Section tone={style === 'campus' ? 'sunken' : 'plain'} shellClassName={cn('grid grid-cols-1 gap-10', COLUMNS[columns.length], style === 'campus' && 'text-center')}>
      {columns.map((c, i) => {
        const Icon = ICONS[c.icon];
        return (
          <div key={i} className={cn('flex flex-col gap-5', style === 'campus' && 'items-center', style === 'slate' && 'border-t border-border-default pt-7')}>
            <span className={cn('inline-flex size-avatar-xl items-center justify-center', ICON_SHAPE[style])}>
              {Icon ? <Icon className="size-[1.625rem]" strokeWidth={1.75} aria-hidden /> : null}
            </span>
            <h2 className={cn('text-xl text-fg-primary', TITLE_FONT[style])}>{text(ctx, c.title)}</h2>
            <p className="max-w-[34rem] text-base leading-relaxed text-fg-muted">{text(ctx, c.text)}</p>
          </div>
        );
      })}
    </Section>
  );
}
