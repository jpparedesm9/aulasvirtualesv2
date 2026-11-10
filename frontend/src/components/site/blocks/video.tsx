import { useTranslations } from 'next-intl';
import { ClickToLoad, VideoFrame } from '@/components/ui';
import type { VideoBlock } from '@/lib/site/types';
import { Section, text, type BlockContext } from './shared';

const YOUTUBE_ID = /^[A-Za-z0-9_-]{11}$/;
export const isYoutubeId = (id: string): boolean => YOUTUBE_ID.test(id);

export function Video({ block, ctx }: { block: VideoBlock; ctx: BlockContext }) {
  const t = useTranslations('common.dataSaver');
  const { youtubeId, title } = block.props;
  // El esquema ya lo valida; se vuelve a comprobar aquí para que un id corrupto nunca forme parte de la URL del iframe.
  if (!isYoutubeId(youtubeId)) return null;
  const heading = text(ctx, title);
  const frame = <VideoFrame src={`https://www.youtube-nocookie.com/embed/${youtubeId}`} title={heading} />;
  return (
    <Section shellClassName="max-w-[60rem]">
      {/* Con el ahorro de datos el iframe de YouTube (peticiones de terceros) no se monta hasta que se pide. */}
      {ctx.dataSaver ? <ClickToLoad label={t('loadVideo')} title={heading} className="aspect-video w-full">{frame}</ClickToLoad> : frame}
    </Section>
  );
}
