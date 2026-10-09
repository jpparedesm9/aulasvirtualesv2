'use client';
import { Plus } from 'lucide-react';
import dynamic from 'next/dynamic';
import { useTranslations } from 'next-intl';
import { Button } from '@/components/ui';
import type { HeroBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ButtonFieldset, LocalizedTextArea, LocalizedTextField, SelectField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';
import { useAlignOptions } from './options';

const ImageEditor = dynamic(() => import('./image-field').then((m) => m.ImageEditor), { ssr: false });

export function HeroForm({ block, change }: FormProps<HeroBlock>) {
  const t = useTranslations('admin.site.properties');
  const ti = useTranslations('admin.site.properties.image');
  const { defaultLocale } = usePanelLocale();
  const ed = useLocalizedEdit();
  const alignOptions = useAlignOptions();
  const { title, subtitle, align, backgroundImage, primaryButton, secondaryButton } = block.props;
  const addButton = () => ({ label: { [defaultLocale]: t('button.defaultLabel') }, href: '/' });
  return (
    <div className="grid gap-6">
      <LocalizedTextField label={t('labels.title')} value={title} path="title" required onChange={(l, v, c) => change({ title: ed.patch(title, l, v) }, c)} />
      <LocalizedTextArea label={t('labels.subtitle')} value={subtitle} path="subtitle" required onChange={(l, v, c) => change({ subtitle: ed.patch(subtitle, l, v) }, c)} />
      <SelectField label={t('labels.align')} value={align ?? 'left'} options={alignOptions} onChange={(v) => change({ align: v })} />
      <ImageEditor propKey="backgroundImage" label={ti('background')} image={backgroundImage} change={change} optional />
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
          <ButtonFieldset key={key} legend={t(`hero.${name}`)} kind="button" value={value} path={key}
            onLabelChange={(l, v, c) => change({ [key]: { label: ed.patch(value.label, l, v) } }, c)}
            onHrefChange={(href, c) => change({ [key]: { href } }, c)}
            onRemove={() => change({ [key]: undefined })} removeLabel={t(`hero.remove${name === 'primary' ? 'Primary' : 'Secondary'}`)} />
        );
      })}
    </div>
  );
}
