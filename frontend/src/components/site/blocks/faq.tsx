import { useTranslations } from 'next-intl';
import { CollapsibleSection } from '@/components/ui';
import { Markdown } from '@/lib/site/markdown';
import type { FaqBlock } from '@/lib/site/types';
import { text, type BlockContext } from './shared';

export function Faq({ block, ctx }: { block: FaqBlock; ctx: BlockContext }) {
  const t = useTranslations('site');
  return (
    <section className="flex flex-col gap-6">
      <h2 className="text-xl font-semibold tracking-tight text-fg-primary">{t('faq')}</h2>
      <div className="flex flex-col gap-4">
        {block.props.items.map((item, i) => (
          <CollapsibleSection key={i} defaultOpen={false} headingLevel={3} wrapTitle title={text(ctx, item.question)}>
            <Markdown source={item.answer} locale={ctx.locale} fallbackLocale={ctx.defaultLocale} className="text-base text-fg-default" />
          </CollapsibleSection>
        ))}
      </div>
    </section>
  );
}
