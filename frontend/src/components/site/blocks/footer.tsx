import type { FooterBlock } from '@/lib/site/types';
import { SiteLinkButton, text, type BlockContext } from './shared';

export function Footer({ block, ctx }: { block: FooterBlock; ctx: BlockContext }) {
  const { text: body, links, contact } = block.props;
  const contactText = text(ctx, contact);
  return (
    <footer className="flex flex-col gap-5 border-t border-border-subtle pt-8 text-sm text-fg-muted @md:flex-row @md:items-start @md:justify-between">
      <div className="flex flex-col gap-2">
        <p>{text(ctx, body)}</p>
        {contactText ? <p>{contactText}</p> : null}
      </div>
      {links.length > 0 ? (
        <ul className="flex flex-wrap gap-x-6 gap-y-3">
          {links.map((l, i) => <li key={i}><SiteLinkButton button={l} ctx={ctx} asButton={false} /></li>)}
        </ul>
      ) : null}
    </footer>
  );
}
