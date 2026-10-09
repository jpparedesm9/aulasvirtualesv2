'use client';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import type { ImageBlock } from '@/lib/site/types';
import { LocalizedTextField, SelectField, useLocalizedEdit } from './fields';
import type { FormProps } from './form-types';
import { ImageEditor } from './image-field';

export function ImageForm({ block, change }: FormProps<ImageBlock>) {
  const t = useTranslations('admin.site.properties.image');
  const ed = useLocalizedEdit();
  const { image, caption, width } = block.props;
  const widthOptions = useMemo(() => [{ value: 'content', label: t('widthContent') }, { value: 'full', label: t('widthFull') }], [t]);
  return (
    <div className="grid gap-6">
      <ImageEditor propKey="image" label={t('block')} image={image} change={change} />
      <LocalizedTextField label={t('caption')} value={caption} path="caption" onChange={(l, v, c) => change({ caption: ed.optional(caption, l, v) }, c)} />
      <SelectField label={t('width')} value={width ?? 'content'} options={widthOptions} onChange={(v) => change({ width: v })} />
    </div>
  );
}
