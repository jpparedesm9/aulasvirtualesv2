'use client';
import { useTranslations } from 'next-intl';
import { useMemo } from 'react';
import type { SelectOption } from '@/components/ui';
import { SITE_ICONS } from '@/lib/site/schema';

export function useAlignOptions(): SelectOption[] {
  const t = useTranslations('admin.site.properties.align');
  return useMemo(() => (['left', 'center', 'right'] as const).map((value) => ({ value, label: t(value) })), [t]);
}

export function useIconOptions(): SelectOption[] {
  const t = useTranslations('admin.site.icons');
  return useMemo(() => SITE_ICONS.map((value) => ({ value, label: t(value) })), [t]);
}
