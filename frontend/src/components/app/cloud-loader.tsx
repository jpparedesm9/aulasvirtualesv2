import { CloudMark } from '@/components/brand/aulas-logo';

/**
 * Nube de carga del landing y de las pantallas de acceso (ADR-0130): la marca de la plataforma centrada sobre un velo del color de
 * fondo, con un vaivén suave. La monta `NavigationFeedback` a los 400 ms de espera cuando `AuthNavigation` se la pasa como `indicator`, así que una navegación
 * rápida nunca la enseña. Dentro del sistema se sigue usando la barra fina.
 */
export function CloudLoader({ label }: { label: string }) {
  return (
    <div data-testid="nav-cloud" className="fixed inset-0 z-50 grid place-items-center bg-bg-app/95">
      <div className="flex flex-col items-center gap-6">
        <CloudMark className="h-16 w-auto text-accent animate-cloud-float motion-reduce:animate-none" />
        <span role="status" className="text-sm text-fg-muted">{label}</span>
      </div>
    </div>
  );
}
