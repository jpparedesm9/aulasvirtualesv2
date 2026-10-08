'use client';
import dynamic from 'next/dynamic';

/** Los diálogos de «Agregar» se cargan al abrirlos por primera vez (presupuesto de bundle por ruta). */
export const LazyAddFileDialog = dynamic(() => import('./add-file-dialog').then((m) => m.AddFileDialog), { loading: () => null });
export const LazyAddLinkDialog = dynamic(() => import('./add-link-dialog').then((m) => m.AddLinkDialog), { loading: () => null });
