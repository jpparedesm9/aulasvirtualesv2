'use client';
import { useTranslations } from 'next-intl';
import type { FooterBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { isAllBlank, LinkField, ListEditor, localePatch, LocalizedTextArea, LocalizedTextField, withLocale } from './fields';
import type { FormProps } from './form-types';

export function FooterForm({ block, change }: FormProps<FooterBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale, tenantName } = usePanelLocale();
  const { text, links, contact } = block.props;
  return (
    <div className="grid gap-6">
      <LocalizedTextArea label={t('labels.text')} value={text} required placeholder={tenantName} onChange={(l, v) => change({ text: localePatch(l, v, defaultLocale) })} />
      <ListEditor legend={t('footer.legend')} items={links} min={0} max={20} itemName={(n) => t('footer.item', { n })} addLabel={t('footer.add')}
        newItem={() => ({ label: { [defaultLocale]: t('footer.newLabel') }, href: '/' })}
        onChange={(next) => change({ links: next })}
        renderItem={(link, _i, update) => (
          <>
            <LocalizedTextField label={t('labels.linkLabel')} value={link.label} required onChange={(l, v) => update({ ...link, label: withLocale(link.label, l, v, defaultLocale) })} />
            <LinkField label={t('labels.linkHref')} value={link.href} onChange={(href) => update({ ...link, href })} />
          </>
        )} />
      <LocalizedTextArea label={t('labels.contact')} value={contact}
        onChange={(l, v) => change({ contact: isAllBlank(withLocale(contact, l, v, defaultLocale)) ? undefined : localePatch(l, v, defaultLocale) })} />
    </div>
  );
}
