'use client';
import { Plus } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import { Button } from '@/components/ui';
import type { SplitBlock } from '@/lib/site/types';
import { lazyPiece } from '../lazy-piece';
import { usePanelLocale } from './context';
import { ButtonFieldset, LocalizedTextArea, LocalizedTextField, SelectField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';

const ImageEditor = lazyPiece(() => import('./image-field').then((m) => m.ImageEditor));

export function SplitForm({ block, change }: FormProps<SplitBlock>) {
  const t = useTranslations('admin.site.properties');
  const { defaultLocale } = usePanelLocale();
  const ed = useLocalizedEdit();
  const sides = useMemo(() => (['start', 'end'] as const).map((value) => ({ value, label: t(`imageSide.${value}`) })), [t]);
  const { title, markdown, image, imageSide, button } = block.props;
  return (
    <div className="grid gap-6">
      <LocalizedTextField label={t('labels.title')} value={title} path="title" required onChange={(l, v, c) => change({ title: ed.patch(title, l, v) }, c)} />
      <LocalizedTextArea label={t('labels.text')} value={markdown} path="markdown" required markdown hint={t('markdownHint')} onChange={(l, v, c) => change({ markdown: ed.patch(markdown, l, v) }, c)} />
      <ImageEditor propKey="image" label={t('split.image')} image={image} change={change} optional hint={t('split.imageHint')} />
      <SelectField label={t('labels.imageSide')} value={imageSide ?? 'end'} options={sides} onChange={(v) => change({ imageSide: v })} />
      {button ? (
        <ButtonFieldset legend={t('split.button')} kind="button" value={button} path="button"
          onLabelChange={(l, v, c) => change({ button: { label: ed.patch(button.label, l, v) } }, c)}
          onHrefChange={(href, c) => change({ button: { href } }, c)}
          onRemove={() => change({ button: undefined })} removeLabel={t('split.removeButton')} />
      ) : (
        <div>
          <Button variant="secondary" size="sm" leading={<Plus aria-hidden strokeWidth={1.75} />}
            onClick={() => change({ button: { label: { [defaultLocale]: t('button.defaultLabel') }, href: '/' } })}>{t('split.addButton')}</Button>
        </div>
      )}
    </div>
  );
}
