'use client';
import { useEffect, useReducer } from 'react';
import type { SiteBlock } from '@/lib/site/types';
import { editorReducer, type EditorState } from '../editor-state';
import { PropertiesPanel } from './index';

export interface HarnessProps {
  block: SiteBlock;
  locales?: readonly string[];
  defaultLocale?: string;
  initialLocale?: string;
  onState?: (state: EditorState) => void;
}

/** Monta `PropertiesPanel` sobre el reductor real del editor (solo para las pruebas). */
export function Harness({ block, locales = ['es', 'en'], defaultLocale = 'es', initialLocale = defaultLocale, onState }: HarnessProps) {
  const [state, dispatch] = useReducer(editorReducer, undefined, (): EditorState => ({ content: { schemaVersion: 1, blocks: [block] }, selectedId: block.id, undo: [], lastEdit: null, locale: initialLocale }));
  useEffect(() => { onState?.(state); }, [state, onState]);
  return (
    <PropertiesPanel block={state.content.blocks[0] ?? null} typeName="Bloque" atLimit={false} onDuplicate={() => {}} onToggleHidden={() => {}} onRemove={() => {}}
      dispatch={dispatch} locale={state.locale} locales={locales} defaultLocale={defaultLocale} tenantName="Instituto Demo" />
  );
}
