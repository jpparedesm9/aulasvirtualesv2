'use client';
import dynamic from 'next/dynamic';

/** El diálogo arrastra el formulario, la lista y las confirmaciones: va en un chunk aparte y solo se descarga al abrirlo. Sin indicador de carga: el diálogo ya trae el suyo. */
export const LazyProfilesDialog = dynamic(() => import('./profiles-dialog').then((m) => m.ProfilesDialog));
