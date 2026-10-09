import { Award, BookOpen, Calendar, CheckCircle2, Clock, FileText, Globe, GraduationCap, Heart, Laptop, Lightbulb, MessageCircle, ShieldCheck, Star, Users, Video, type LucideIcon } from 'lucide-react';
import type { FeaturesBlock, SiteIcon } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { text, type BlockContext } from './shared';

// Catálogo cerrado (SITE_ICONS): importaciones con nombre, nunca el conjunto completo de lucide.
export const ICONS: Record<SiteIcon, LucideIcon> = {
  'book-open': BookOpen, users: Users, award: Award, clock: Clock, 'shield-check': ShieldCheck, video: Video,
  'message-circle': MessageCircle, globe: Globe, laptop: Laptop, calendar: Calendar, star: Star, heart: Heart,
  lightbulb: Lightbulb, 'graduation-cap': GraduationCap, 'file-text': FileText, 'check-circle': CheckCircle2,
};

const COLUMNS: Record<number, string> = { 2: '@md:grid-cols-2', 3: '@md:grid-cols-3', 4: '@md:grid-cols-2 @lg:grid-cols-4' };

export function Features({ block, ctx }: { block: FeaturesBlock; ctx: BlockContext }) {
  const { columns } = block.props;
  return (
    <section className={cn('grid grid-cols-1 gap-8', COLUMNS[columns.length])}>
      {columns.map((c, i) => {
        const Icon = ICONS[c.icon];
        return (
          <div key={i} className="flex flex-col gap-4">
            <span className="inline-flex size-avatar-md items-center justify-center rounded-lg bg-accent-soft text-fg-link">
              {Icon ? <Icon className="size-icon-lg" strokeWidth={1.75} aria-hidden /> : null}
            </span>
            <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{text(ctx, c.title)}</h2>
            <p className="text-sm text-fg-muted">{text(ctx, c.text)}</p>
          </div>
        );
      })}
    </section>
  );
}
