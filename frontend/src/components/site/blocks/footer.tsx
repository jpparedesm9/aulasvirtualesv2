import type { FooterBlock } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { Shell, SiteLinkButton, styleOf, text, type BlockContext } from './shared';

// Pie a sangre sobre el color inverso del tema: cierra la portada con contacto y enlaces. En el tema oscuro (laboratorio) el inverso es
// claro y cortaría la página: allí el pie va hundido, con un filete.
export function Footer({ block, ctx }: { block: FooterBlock; ctx: BlockContext }) {
  const { text: body, links, contact } = block.props;
  const contactText = text(ctx, contact);
  const dark = styleOf(ctx) === 'slate';
  const linkClass = dark ? 'text-fg-default hover:text-fg-link' : 'text-fg-on-strong hover:text-fg-on-strong hover:underline';
  return (
    <footer className={cn('py-11 text-sm', dark ? 'border-t border-border-subtle bg-bg-sunken text-fg-default' : 'bg-bg-inverse text-fg-on-strong')}>
      <Shell className="flex flex-col gap-8 @3xl:flex-row @3xl:items-start @3xl:justify-between">
        <div className="flex max-w-[36rem] flex-col gap-3">
          <p className="text-base">{text(ctx, body)}</p>
          {contactText ? <p className="whitespace-pre-line opacity-75">{contactText}</p> : null}
        </div>
        {links.length > 0 ? (
          <ul className="flex flex-wrap gap-x-8 gap-y-4">
            {links.map((l, i) => <li key={i}><SiteLinkButton button={l} ctx={ctx} asButton={false} className={cn('underline-offset-4', linkClass)} /></li>)}
          </ul>
        ) : null}
      </Shell>
    </footer>
  );
}
