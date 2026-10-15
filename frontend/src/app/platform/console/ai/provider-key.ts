import type { AiProvider } from '@/lib/api/types';

/** Clave de mensaje (espacio `platformAi`) con el nombre visible de cada proveedor. */
export const PROVIDER_KEY: Record<AiProvider, 'bedrock' | 'deepinfra' | 'anthropic'> = { BEDROCK: 'bedrock', DEEPINFRA: 'deepinfra', ANTHROPIC: 'anthropic' };
