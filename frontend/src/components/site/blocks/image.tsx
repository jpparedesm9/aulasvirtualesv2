import type { ImageBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { MEDIA_SHAPE, Shell, SiteImg, assetUrl, styleOf, text, type BlockContext } from './shared';

// Las formas de arco y de gota del héroe no sirven para fotos de proporción libre: aquí se usan esquinas.
const CONTENT_SHAPE = { ...MEDIA_SHAPE, campus: 'rounded-lg', sunset: 'rounded-[2rem]' };

export function SiteImageBlock({ block, ctx }: { block: ImageBlock; ctx: BlockContext }) {
  const { image, caption, width = 'content' } = block.props;
  if (assetUrl(ctx, image) === null) return null;
  const captionText = text(ctx, caption);
  const figure = (
    <figure className="w-full">
      <SiteImg image={image} ctx={ctx} className={cn('h-auto w-full object-cover', width === 'content' && CONTENT_SHAPE[styleOf(ctx)])} />
      {captionText ? <figcaption className={cn('mt-5 text-center text-sm text-fg-muted', width === 'full' && 'px-6')}>{captionText}</figcaption> : null}
    </figure>
  );
  return width === 'full' ? <div className="py-9">{figure}</div> : <div className="py-11"><Shell className="max-w-[56rem]">{figure}</Shell></div>;
}
