import { Skeleton } from '@/components/ui/skeleton';

/** Esqueleto genérico de una página (título + tabla). Solo se muestra si una navegación pasa de 1 s (ver NavigationFeedback). */
export function PageSkeleton() {
  return (
    <div className="flex flex-col gap-7">
      <Skeleton variant="text" className="h-9 w-64" />
      <div className="flex flex-col gap-5 rounded-xl p-6 ring-1 ring-inset ring-border-subtle">
        <Skeleton variant="text" className="h-6 w-full" />
        {[0, 1, 2, 3, 4].map((i) => <Skeleton key={i} variant="text" className="h-8 w-full" />)}
      </div>
    </div>
  );
}
