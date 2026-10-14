import { isBrandNew } from './brand-new';

describe('isBrandNew', () => {
  const empty = { schemaVersion: 1 as const, blocks: [] };
  it('is true only for an empty draft that was never published', () => {
    expect(isBrandNew({ draft: empty, publishedVersion: 0 })).toBe(true);
    expect(isBrandNew({ draft: empty, publishedVersion: 1 })).toBe(false);
    expect(isBrandNew({ draft: { schemaVersion: 1, blocks: [{ id: 's', type: 'spacer', props: { size: 'M' } }] }, publishedVersion: 0 })).toBe(false);
  });
});
