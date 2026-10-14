import { Markdown } from '@/lib/site/markdown';
import type { RichTextBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { ALIGN_CLASS, Section, type BlockContext } from './shared';

export function RichText({ block, ctx }: { block: RichTextBlock; ctx: BlockContext }) {
  const { markdown, align = 'left' } = block.props;
  return (
    <Section shellClassName={cn('max-w-[44rem] text-lg leading-relaxed text-fg-default', ALIGN_CLASS[align])}>
      <Markdown source={markdown} locale={ctx.locale} fallbackLocale={ctx.defaultLocale} />
    </Section>
  );
}
