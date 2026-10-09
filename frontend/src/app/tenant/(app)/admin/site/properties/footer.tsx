'use client';
import { useTranslations } from 'next-intl';
import type { FooterBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { LinkField, ListEditor, LocalizedTextArea, LocalizedTextField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

export function FooterForm({ block, change }: FormProps<FooterBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale, tenantName } = usePanelLocale();
  const ed = useLocalizedEdit();
  const { text, links, contact } = block.props;
  return (
    <div className="grid gap-6">
      <LocalizedTextArea label={t('labels.text')} value={text} path="text" required placeholder={tenantName} onChange={(l, v, c) => change({ text: ed.patch(text, l, v) }, c)} />
      <ListEditor legend={t('footer.legend')} items={links} min={0} max={20} itemName={(n) => t('footer.item', { n })} addLabel={t('footer.add')}
        newItem={() => ({ label: { [defaultLocale]: t('footer.newLabel') }, href: '/' })}
        onChange={(next, c) => change({ links: next }, c)}
        renderItem={(link, i, update) => (
          <>
            <LocalizedTextField label={t('labels.linkLabel')} value={link.label} path={`links.${i}.label`} required onChange={(l, v, c) => update({ ...link, label: ed.merge(link.label, l, v) }, c)} />
            <LinkField label={t('labels.linkHref')} value={link.href} path={`links.${i}.href`} onChange={(href, c) => update({ ...link, href }, c)} />
          </>
        )} />
      <LocalizedTextArea label={t('labels.contact')} value={contact} path="contact"
        onChange={(l, v, c) => change({ contact: ed.optional(contact, l, v) }, c)} />
    </div>
  );
}
