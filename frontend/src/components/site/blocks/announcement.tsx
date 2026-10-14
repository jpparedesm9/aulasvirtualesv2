import { Alert } from '@/components/ui/alert';
import type { AnnouncementBlock } from '@/lib/site/types';
import { Shell, SiteLinkButton, text, type BlockContext } from './shared';

export function Announcement({ block, ctx }: { block: AnnouncementBlock; ctx: BlockContext }) {
  const { tone, text: body, link } = block.props;
  return (
    <section className="py-7">
      <Shell><Alert tone={tone}>
        <p>{text(ctx, body)}</p>
        {link ? <p className="mt-2"><SiteLinkButton button={link} ctx={ctx} asButton={false} /></p> : null}
      </Alert></Shell>
    </section>
  );
}
