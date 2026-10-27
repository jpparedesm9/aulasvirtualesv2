'use client';
import dynamic from 'next/dynamic';

/**
 * El panel de conocimiento (pestañas, transcripción) y la búsqueda en los vídeos van en chunks propios: solo se descargan bajo un vídeo
 * transcrito o en un curso con alguno (presupuesto de bundle por ruta). Sin conocimiento no pintan nada, así que tampoco hay esqueleto.
 */
export const LazyVideoKnowledgePanel = dynamic(() => import('./video-knowledge-panel').then((m) => m.VideoKnowledgePanel), { loading: () => null });
export const LazyVideoSearch = dynamic(() => import('./video-search').then((m) => m.VideoSearch), { loading: () => null });
