import type { ImageBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { SiteImg, assetUrl, text, type BlockContext } from './shared';

export function SiteImageBlock({ block, ctx }: { block: ImageBlock; ctx: BlockContext }) {
  const { image, caption, width = 'content' } = block.props;
  if (assetUrl(ctx, image) === null) return null;
  const captionText = text(ctx, caption);
  return (
    <figure className={cn('w-full', width === 'content' && 'mx-auto max-w-prose px-6 @md:px-0')}>
      <SiteImg image={image} ctx={ctx} className={cn('h-auto w-full object-cover', width === 'content' && 'rounded-lg')} />
      {captionText ? <figcaption className="mt-3 text-center text-sm text-fg-muted">{captionText}</figcaption> : null}
    </figure>
  );
}
