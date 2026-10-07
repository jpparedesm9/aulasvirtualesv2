import { LazyGallery } from '@/design/lazy-gallery';
import { requireCapability } from '@/lib/auth/server';
import { tenantRequest } from '@/lib/tenant/request';

export default async function DesignPage({ searchParams }: { searchParams: Promise<{ preview?: string }> }) {
  const { preview } = await searchParams;
  // Galería de componentes y vista previa del editor de tema (iframe ?preview=1): solo para quien puede gestionar el tema.
  await requireCapability(preview === '1' ? '/design?preview=1' : '/design', 'tenant:theme:manage');
  const { nonce } = await tenantRequest();
  return <LazyGallery preview={preview === '1'} nonce={nonce} />;
}
