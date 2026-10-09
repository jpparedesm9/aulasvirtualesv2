import type { DeepPatch } from '../editor-state';
import type { SiteBlock } from '@/lib/site/types';

export interface FormProps<T extends SiteBlock> {
  block: T;
  /** `dispatch({ type: 'update', id, patch })` del bloque: `undefined` en el parche borra la clave. `coalesce` agrupa una ráfaga de escritura. */
  change: (patch: DeepPatch, coalesce?: string) => void;
}
