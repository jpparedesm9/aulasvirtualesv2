'use client';
import dynamic from 'next/dynamic';

/** El panel de comentarios (lista, hilo y formulario) va en su propio chunk: se descarga solo bajo un vídeo S3 (presupuesto de bundle por ruta). Sin espacio no pinta nada, así que tampoco hay esqueleto. */
export const LazyVideoCommentsPanel = dynamic(() => import('./panel').then((m) => m.VideoCommentsPanel), { loading: () => null });
