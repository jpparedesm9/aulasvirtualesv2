'use client';
import { Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import { Button } from '@/components/ui';
import type { AnnouncementBlock } from '@/lib/site/types';
import { usePanelLocale } from './context';
import { ButtonFieldset, localePatch, LocalizedTextArea, SelectField } from './fields';
import type { FormProps } from './form-types';

export function AnnouncementForm({ block, change }: FormProps<AnnouncementBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const tones = useMemo(() => (['info', 'success', 'warning'] as const).map((value) => ({ value, label: t(`tone.${value}`) })), [t]);
  const { tone, text, link } = block.props;
  return (
    <div className="grid gap-6">
      <SelectField label={t('labels.tone')} value={tone} options={tones} onChange={(v) => change({ tone: v })} />
      <LocalizedTextArea label={t('labels.text')} value={text} required onChange={(l, v) => change({ text: localePatch(l, v, defaultLocale) })} />
      {link ? (
        <ButtonFieldset legend={t('announcement.link')} kind="link" value={link}
          onLabelChange={(l, v) => change({ link: { label: localePatch(l, v, defaultLocale) } })}
          onHrefChange={(href) => change({ link: { href } })}
          onRemove={() => change({ link: undefined })} removeLabel={t('announcement.removeLink')} />
      ) : (
        <div>
          <Button variant="secondary" size="sm" leading={<Plus aria-hidden strokeWidth={1.75} />}
            onClick={() => change({ link: { label: { [defaultLocale]: t('button.defaultLabel') }, href: '/' } })}>{t('announcement.addLink')}</Button>
        </div>
      )}
    </div>
  );
}
