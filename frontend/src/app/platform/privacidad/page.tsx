import type { Metadata } from 'next';
import { getTranslations } from 'next-intl/server';
import { LegalDocument } from '@/components/legal/legal-document';

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations('legal');
  return { title: t('privacy.metaTitle'), description: t('privacy.metaDescription'), robots: { index: true, follow: true } };
}

/** Página pública del dominio principal (borrador pendiente de revisión del propietario). Las instituciones no la sirven. */
export default function Page() {
  return <LegalDocument kind="privacy" />;
}
