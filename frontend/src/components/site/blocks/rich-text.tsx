import { Markdown } from '@/lib/site/markdown';
import type { RichTextBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { ALIGN_CLASS, type BlockContext } from './shared';

export function RichText({ block, ctx }: { block: RichTextBlock; ctx: BlockContext }) {
  const { markdown, align = 'left' } = block.props;
  return (
    <section className={cn('mx-auto w-full max-w-prose px-6 text-base leading-relaxed text-fg-default @md:px-0', ALIGN_CLASS[align])}>
      <Markdown source={markdown} locale={ctx.locale} fallbackLocale={ctx.defaultLocale} />
    </section>
  );
}
