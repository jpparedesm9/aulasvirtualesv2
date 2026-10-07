'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** La galería importa todo `@/components/ui`: se divide en un chunk aparte para que `/design` respete el presupuesto de JS inicial. */
const Gallery = dynamic(() => import('./gallery').then((m) => m.Gallery), {
  loading: () => <div className="grid gap-6" aria-hidden><Skeleton variant="text" className="w-1/3" /><Skeleton /><Skeleton /></div>,
});

export function LazyGallery({ preview, nonce }: { preview: boolean; nonce: string }) {
  return <Gallery preview={preview} nonce={nonce} />;
}
