'use client';
import { useEffect, useReducer } from 'react';
import type { SiteBlock } from '@/lib/site/types';
import { EditorDataProvider } from '../editor-data';
import { editorReducer, type EditorState } from '../editor-state';
import { BlockPanel } from './block-panel';

export interface HarnessProps {
  block: SiteBlock;
  locales?: readonly string[];
  defaultLocale?: string;
  initialLocale?: string;
  onState?: (state: EditorState) => void;
  /** assetId -> URL conocidas por el editor al montar. */
  assets?: Record<string, string>;
}

/** Monta `BlockPanel` (sin la carga diferida de `PropertiesPanel`) sobre el reductor real del editor (solo para las pruebas). */
export function Harness({ block, locales = ['es', 'en'], defaultLocale = 'es', initialLocale = defaultLocale, onState, assets = {} }: HarnessProps) {
  const [state, dispatch] = useReducer(editorReducer, undefined, (): EditorState => ({ content: { schemaVersion: 1, blocks: [block] }, selectedId: block.id, undo: [], lastEdit: null, locale: initialLocale }));
  useEffect(() => { onState?.(state); }, [state, onState]);
  return (
    <EditorDataProvider initialAssets={assets}>
    <BlockPanel block={state.content.blocks[0]!} typeName="Bloque" atLimit={false} onDuplicate={() => {}} onToggleHidden={() => {}} onRemove={() => {}}
      dispatch={dispatch} locale={state.locale} locales={locales} defaultLocale={defaultLocale} tenantName="Instituto Demo" />
    </EditorDataProvider>
  );
}
