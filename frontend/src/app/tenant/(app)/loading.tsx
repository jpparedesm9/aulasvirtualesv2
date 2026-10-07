import { Skeleton } from '@/components/ui';

export default function Loading() {
  return (
    <div className="flex flex-col gap-[1.75rem]" aria-busy="true">
      <Skeleton variant="text" className="h-9 w-64" />
      <div className="grid gap-6 sm:grid-cols-3">
        <Skeleton /><Skeleton /><Skeleton />
      </div>
    </div>
  );
}
