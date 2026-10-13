'use client';
import { createContext, useContext } from 'react';

type Reveal = (sectionId: string) => void;

const SectionFoldContext = createContext<Reveal>(() => {});

/** Lo provee `ContentEditor`; sin proveedor (pruebas aisladas de filas o del menú «Agregar») no hace nada. */
export const SectionFoldProvider = SectionFoldContext.Provider;

/** Devuelve la función que despliega una sección plegada, para que lo movido o agregado a ella no quede oculto. */
export function useRevealSection(): Reveal {
  return useContext(SectionFoldContext);
}
