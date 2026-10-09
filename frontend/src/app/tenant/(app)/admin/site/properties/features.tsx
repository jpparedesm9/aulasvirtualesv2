'use client';
import { useTranslations } from 'next-intl';
import { ICONS } from '@/components/site/blocks/features';
import type { FeaturesBlock, SiteIcon } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ListEditor, LocalizedTextArea, LocalizedTextField, SelectField, withLocale } from './fields';
import type { FormProps } from './form-types';
import { useIconOptions } from './options';

export function FeaturesForm({ block, change }: FormProps<FeaturesBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const iconOptions = useIconOptions();
  return (
    <ListEditor legend={t('features.legend')} items={block.props.columns} min={2} max={4} itemName={(n) => t('features.item', { n })} addLabel={t('features.add')}
      newItem={() => ({ icon: 'star' as SiteIcon, title: { [defaultLocale]: t('features.newTitle') }, text: { [defaultLocale]: t('features.newText') } })}
      onChange={(columns) => change({ columns })}
      renderItem={(col, _i, update) => {
        const Icon = ICONS[col.icon];
        return (
          <>
            <SelectField label={t('labels.icon')} value={col.icon} options={iconOptions} onChange={(icon) => update({ ...col, icon: icon as SiteIcon })}
              preview={Icon ? <Icon strokeWidth={1.75} /> : null} />
            <LocalizedTextField label={t('labels.title')} value={col.title} required onChange={(l, v) => update({ ...col, title: withLocale(col.title, l, v, defaultLocale) })} />
            <LocalizedTextArea label={t('labels.text')} value={col.text} required onChange={(l, v) => update({ ...col, text: withLocale(col.text, l, v, defaultLocale) })} />
          </>
        );
      }} />
  );
}
