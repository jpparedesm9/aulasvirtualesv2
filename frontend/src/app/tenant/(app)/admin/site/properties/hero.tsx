'use client';
import { Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { Button } from '@/components/ui';
import type { HeroBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ButtonFieldset, localePatch, LocalizedTextArea, LocalizedTextField, SelectField } from './fields';
import type { FormProps } from './form-types';
import { useAlignOptions } from './options';

export function HeroForm({ block, change }: FormProps<HeroBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const alignOptions = useAlignOptions();
  const { title, subtitle, align, primaryButton, secondaryButton } = block.props;
  const addButton = () => ({ label: { [defaultLocale]: t('button.defaultLabel') }, href: '/' });
  return (
    <div className="grid gap-6">
      <LocalizedTextField label={t('labels.title')} value={title} required onChange={(l, v) => change({ title: localePatch(l, v, defaultLocale) })} />
      <LocalizedTextArea label={t('labels.subtitle')} value={subtitle} required onChange={(l, v) => change({ subtitle: localePatch(l, v, defaultLocale) })} />
      <SelectField label={t('labels.align')} value={align ?? 'left'} options={alignOptions} onChange={(v) => change({ align: v })} />
      {(['primaryButton', 'secondaryButton'] as const).map((key) => {
        const value = key === 'primaryButton' ? primaryButton : secondaryButton;
        const name = key === 'primaryButton' ? 'primary' : 'secondary';
        if (!value) {
          return (
            <div key={key}>
              <Button variant="secondary" size="sm" leading={<Plus aria-hidden strokeWidth={1.75} />} onClick={() => change({ [key]: addButton() })}>{t(`hero.add${name === 'primary' ? 'Primary' : 'Secondary'}`)}</Button>
            </div>
          );
        }
        return (
          <ButtonFieldset key={key} legend={t(`hero.${name}`)} kind="button" value={value}
            onLabelChange={(l, v) => change({ [key]: { label: localePatch(l, v, defaultLocale) } })}
            onHrefChange={(href) => change({ [key]: { href } })}
            onRemove={() => change({ [key]: undefined })} removeLabel={t(`hero.remove${name === 'primary' ? 'Primary' : 'Secondary'}`)} />
        );
      })}
    </div>
  );
}
