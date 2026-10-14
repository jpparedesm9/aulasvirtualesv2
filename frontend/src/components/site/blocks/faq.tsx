import { useTranslations } from 'next-intl';
import { CollapsibleSection } from '@/components/ui';
import { Markdown } from '@/lib/site/markdown';
import type { FaqBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { Section, TITLE_FONT, styleOf, text, type BlockContext } from './shared';

export function Faq({ block, ctx }: { block: FaqBlock; ctx: BlockContext }) {
  const t = useTranslations('site');
  return (
    <Section shellClassName="grid gap-9 @3xl:grid-cols-[1fr_2fr] @3xl:gap-13">
      <h2 className={cn('text-[clamp(1.75rem,3.6cqi,2.75rem)] leading-[1.1] text-fg-primary', TITLE_FONT[styleOf(ctx)])}>{t('faq')}</h2>
      <div className="flex flex-col gap-4">
        {block.props.items.map((item, i) => (
          <CollapsibleSection key={i} defaultOpen={false} headingLevel={3} wrapTitle title={text(ctx, item.question)}>
            <Markdown source={item.answer} locale={ctx.locale} fallbackLocale={ctx.defaultLocale} className="text-base text-fg-default" />
          </CollapsibleSection>
        ))}
      </div>
    </Section>
  );
}
