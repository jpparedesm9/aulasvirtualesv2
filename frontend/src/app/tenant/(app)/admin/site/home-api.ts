import { api } from '@/lib/api/client';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';

/** Llamadas del editor de la portada que hacen falta desde el principio (cargar y guardar el borrador). Las de publicar viven en `publish-actions`. */
export const fetchHome = () => api.get<SiteHomeAdmin>('tenant/site/home');
export const saveDraft = (content: SiteContent, expectedVersion: number) => api.put<{ draftVersion: number }>('tenant/site/home/draft', { expectedVersion, content });
