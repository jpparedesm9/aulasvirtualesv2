import en from '../../../../../../messages/en.json';
import es from '../../../../../../messages/es.json';
import { DEFAULT_TEXT_KEYS } from './editor-state';

const lookup = (messages: unknown, path: string): unknown =>
  path.split('.').reduce<unknown>((node, part) => (node && typeof node === 'object' ? (node as Record<string, unknown>)[part] : undefined), messages);

describe('admin.site.defaults', () => {
  it.each([['es', es], ['en', en]])('has a non-empty message for every DEFAULT_TEXT_KEYS entry (%s)', (_name, messages) => {
    for (const key of DEFAULT_TEXT_KEYS) {
      const text = lookup(messages, `admin.site.defaults.${key}`);
      expect(typeof text, key).toBe('string');
      expect((text as string).trim().length, key).toBeGreaterThan(0);
    }
  });
});
