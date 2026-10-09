'use client';
import { Monitor, Smartphone, Tablet, type LucideIcon } from 'lucide-react';
import { ToggleGroup } from 'radix-ui';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export type Device = 'desktop' | 'tablet' | 'mobile';

/** Anchos del marco. El contenido de dentro es un contenedor CSS (`@container`), así que los bloques responden a este ancho y no al de la ventana. */
const FRAME_WIDTH: Record<Device, string> = { desktop: 'w-full', tablet: 'w-[48rem]', mobile: 'w-[24rem]' };
const ICONS: Record<Device, LucideIcon> = { desktop: Monitor, tablet: Tablet, mobile: Smartphone };
const DEVICES: readonly Device[] = ['desktop', 'tablet', 'mobile'];

/** Marco de dispositivo con un control segmentado (escritorio / tableta / móvil); `actions` se pinta a la izquierda del control. */
export function DeviceFrame({ children, actions }: { children: ReactNode; actions?: ReactNode }) {
  const t = useTranslations('admin.site.device');
  const [device, setDevice] = useState<Device>('desktop');
  return (
    <div className="grid gap-5">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div className="flex items-center gap-3">{actions}</div>
        <ToggleGroup.Root type="single" value={device} onValueChange={(v) => { if (v) setDevice(v as Device); }} aria-label={t('label')}
          className="inline-flex items-center gap-1 rounded-md bg-fill-subtle p-1">
          {DEVICES.map((d) => {
            const Icon = ICONS[d];
            return (
              <ToggleGroup.Item key={d} value={d}
                className="inline-flex h-control-sm items-center gap-3 rounded-sm px-4 text-sm font-medium text-fg-muted transition-colors duration-150 focus-visible:focus-ring data-[state=on]:bg-bg-surface data-[state=on]:text-fg-primary data-[state=on]:shadow-xs">
                <Icon aria-hidden strokeWidth={1.75} className="size-icon" />
                {t(d)}
              </ToggleGroup.Item>
            );
          })}
        </ToggleGroup.Root>
      </div>
      <div data-testid="device-frame" data-device={device}
        className={cn('mx-auto max-w-full overflow-hidden rounded-xl border border-border-default bg-bg-app shadow-sm transition-[width] duration-200 motion-reduce:transition-none', FRAME_WIDTH[device])}>
        {children}
      </div>
    </div>
  );
}
