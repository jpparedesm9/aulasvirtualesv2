import { LazyGallery } from '@/design/lazy-gallery';
import { tenantRequest } from '@/lib/tenant/request';

export default async function DesignPage({ searchParams }: { searchParams: Promise<{ preview?: string }> }) {
  const { preview } = await searchParams;
  const { nonce } = await tenantRequest();
  return <LazyGallery preview={preview === '1'} nonce={nonce} />;
}
