'use client';
import { Monitor, Smartphone, Tablet, type LucideIcon } from 'lucide-react';
import { ToggleGroup } from 'radix-ui';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type ReactNode } from 'react';

export type Device = 'desktop' | 'tablet' | 'mobile';

/** Ancho nominal de cada dispositivo, en rem. */
const NOMINAL_REM: Record<Device, number> = { desktop: 75, tablet: 48, mobile: 24 };
const ICONS: Record<Device, LucideIcon> = { desktop: Monitor, tablet: Tablet, mobile: Smartphone };
const DEVICES: readonly Device[] = ['desktop', 'tablet', 'mobile'];

const rootFontPx = () => parseFloat(getComputedStyle(document.documentElement).fontSize) || 16;

/**
 * Marco de dispositivo con un control segmentado (escritorio / tableta / móvil); `actions` se pinta a la izquierda del control.
 *
 * La vista previa se pinta SIEMPRE a su ancho nominal (el contenido es un `@container`: los bloques deben ver el ancho del dispositivo,
 * no el de la columna del editor, que es mucho menor) y se reduce con `transform: scale()` hasta caber en la columna. El contenedor
 * exterior (`stage`) toma el ancho y el alto ya escalados porque `transform` no modifica el flujo. Los estilos en línea son válidos con la
 * CSP del repo (`style-src-attr 'unsafe-inline'`, como el ancho de `ProgressBar`).
 */
export function DeviceFrame({ children, actions }: { children: ReactNode; actions?: ReactNode }) {
  const t = useTranslations('admin.site.device');
  const [device, setDevice] = useState<Device>('desktop');
  const [available, setAvailable] = useState<{ width: number; fontPx: number } | null>(null);
  const [contentHeight, setContentHeight] = useState(0);
  const viewportRef = useRef<HTMLDivElement>(null);
  const frameRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const viewport = viewportRef.current;
    const frame = frameRef.current;
    if (!viewport || !frame || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver((entries) => {
      for (const entry of entries) {
        if (entry.target === viewport) setAvailable({ width: entry.contentRect.width, fontPx: rootFontPx() });
        else if (entry.target === frame) setContentHeight(entry.contentRect.height);
      }
    });
    ro.observe(viewport);
    ro.observe(frame);
    return () => ro.disconnect();
  }, []);

  const nominal = NOMINAL_REM[device] * (available?.fontPx ?? 16);
  const scale = available === null || available.width <= 0 ? 1 : Math.min(1, available.width / nominal);
  return (
    <div className="grid gap-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div className="flex min-w-0 flex-wrap items-center gap-3">{actions}</div>
        <ToggleGroup.Root type="single" value={device} onValueChange={(v) => { if (v) setDevice(v as Device); }} aria-label={t('label')}
          className="inline-flex items-center gap-1 rounded-md bg-fill-subtle p-1">
          {DEVICES.map((d) => {
            const Icon = ICONS[d];
            return (
              <ToggleGroup.Item key={d} value={d}
                className="inline-flex min-h-control-sm items-center gap-3 rounded-sm px-4 text-sm font-medium text-fg-muted transition-colors duration-150 focus-visible:focus-ring data-[state=on]:bg-bg-surface data-[state=on]:text-fg-primary data-[state=on]:shadow-xs">
                <Icon aria-hidden strokeWidth={1.75} className="size-icon" />
                {t(d)}
              </ToggleGroup.Item>
            );
          })}
        </ToggleGroup.Root>
      </div>
      <div ref={viewportRef} data-testid="device-viewport" className="w-full min-w-0">
        <div data-testid="device-stage" className="mx-auto overflow-hidden rounded-xl" style={{ width: nominal * scale, height: contentHeight ? contentHeight * scale : undefined }}>
          <div ref={frameRef} data-testid="device-frame" data-device={device}
            className="overflow-hidden rounded-xl border border-border-default bg-bg-app shadow-sm motion-reduce:transition-none"
            style={{ width: `${NOMINAL_REM[device]}rem`, transform: `scale(${scale})`, transformOrigin: 'top left', ['--canvas-scale' as string]: scale }}>
            {children}
          </div>
        </div>
      </div>
    </div>
  );
}
