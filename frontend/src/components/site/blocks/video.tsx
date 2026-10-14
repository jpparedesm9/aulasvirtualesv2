import { VideoFrame } from '@/components/ui';
import type { VideoBlock } from '@/lib/site/types';
import { Section, text, type BlockContext } from './shared';

const YOUTUBE_ID = /^[A-Za-z0-9_-]{11}$/;
export const isYoutubeId = (id: string): boolean => YOUTUBE_ID.test(id);

export function Video({ block, ctx }: { block: VideoBlock; ctx: BlockContext }) {
  const { youtubeId, title } = block.props;
  // El esquema ya lo valida; se vuelve a comprobar aquí para que un id corrupto nunca forme parte de la URL del iframe.
  if (!isYoutubeId(youtubeId)) return null;
  return (
    <Section shellClassName="max-w-[60rem]">
      <VideoFrame src={`https://www.youtube-nocookie.com/embed/${youtubeId}`} title={text(ctx, title)} />
    </Section>
  );
}
