import { describe, it, expect } from 'vitest';
import {
  ArscError,
  findResourceIds,
  readStringValues,
  replaceStringResource,
} from '../../src/utils/arsc.js';

import { sample } from '../helpers/arscBuilder.js';

// The tables come from tests/helpers/arscBuilder.ts, built by hand in the layouts aapt2 produces.

describe('findResourceIds', () => {
  it('returns ids built from package, type and entry index', () => {
    const ids = findResourceIds(sample(), [
      { type: 'drawable', name: 'gs_pets' },
      { type: 'drawable', name: 'gs_download' },
      { type: 'string', name: 'label_internal' },
      { type: 'string', name: 'other_text' },
    ]);
    expect(Object.fromEntries(ids)).toEqual({
      'drawable/gs_pets': 0x7f010000,
      'drawable/gs_download': 0x7f010001,
      'string/label_internal': 0x7f020000,
      'string/other_text': 0x7f020001,
    });
  });

  it('leaves out names that are not there or are of another type', () => {
    const ids = findResourceIds(sample(), [
      { type: 'string', name: 'missing' },
      { type: 'drawable', name: 'label_internal' },
    ]);
    expect(ids.size).toBe(0);
  });

  it('finds an entry whose value is not a string', () => {
    const ids = findResourceIds(sample(), [{ type: 'string', name: 'some_color' }]);
    expect(ids.get('string/some_color')).toBe(0x7f020002);
  });

  it('rejects data that is not a resource table', () => {
    expect(() => findResourceIds(Buffer.from('not a table'), [])).toThrow(ArscError);
    const broken = sample();
    broken.writeUInt32LE(broken.length + 4, 4);
    expect(() => findResourceIds(broken, [])).toThrow(ArscError);
  });
});

describe('readStringValues', () => {
  it('reads the value of every configuration, whatever the entry layout', () => {
    // default, de, fr (sparse), it (compact entry), es (16-bit offsets)
    expect(readStringValues(sample(), 'label_internal')).toEqual([
      'Internal',
      'Intern',
      'Interne',
      'Interno',
      'Interne',
    ]);
  });
});

describe('replaceStringResource', () => {
  const TEXT = 'Check for updates';

  for (const [label, options] of [
    ['a UTF-8 pool with styles', { utf8: true, styles: 2 }],
    ['a UTF-8 pool without styles', { utf8: true, styles: 0 }],
    ['a UTF-16 pool with styles', { utf8: false, styles: 3 }],
  ] as const) {
    it(`points every configuration of the resource at the new text in ${label}`, () => {
      const before = sample(options);
      const result = replaceStringResource(before, 'label_internal', TEXT);
      expect(result.entriesChanged).toBe(5);
      expect(result.arsc.readUInt32LE(4)).toBe(result.arsc.length);
      expect(readStringValues(result.arsc, 'label_internal')).toEqual(Array(5).fill(TEXT));
      // Other resources keep their values and ids.
      expect(readStringValues(result.arsc, 'other_text')).toEqual(['Other text', 'Other text']);
      const ids = findResourceIds(result.arsc, [
        { type: 'string', name: 'label_internal' },
        { type: 'drawable', name: 'gs_download' },
      ]);
      expect(ids.get('string/label_internal')).toBe(0x7f020000);
      expect(ids.get('drawable/gs_download')).toBe(0x7f010001);
    });
  }

  it('only appends to the global pool: existing strings keep their index and the styles stay valid', () => {
    const before = sample({ utf8: true, styles: 2 });
    const after = replaceStringResource(before, 'label_internal', TEXT).arsc;
    const read = (buf: Buffer) => {
      const count = buf.readUInt32LE(12 + 8);
      const styles = buf.readUInt32LE(12 + 12);
      const stringsStart = buf.readUInt32LE(12 + 20);
      const stylesStart = buf.readUInt32LE(12 + 24);
      const offsets = Array.from({ length: count }, (_, i) => buf.readUInt32LE(12 + 28 + i * 4));
      const styleBytes = buf.subarray(12 + stylesStart, 12 + buf.readUInt32LE(12 + 4));
      return { count, styles, stringsStart, offsets, styleBytes };
    };
    const a = read(before);
    const b = read(after);
    expect(b.count).toBe(a.count + 1);
    expect(b.styles).toBe(a.styles);
    expect(b.offsets.slice(0, a.count)).toEqual(a.offsets);
    expect(b.styleBytes.equals(a.styleBytes)).toBe(true);
    // The text of the earlier strings is untouched.
    expect(readStringValues(after, 'other_text')).toEqual(readStringValues(before, 'other_text'));
  });

  it('clears the sorted flag of the pool it appended to', () => {
    const before = sample();
    before.writeUInt32LE(before.readUInt32LE(12 + 16) | 0x1, 12 + 16);
    const after = replaceStringResource(before, 'label_internal', TEXT).arsc;
    expect(after.readUInt32LE(12 + 16) & 0x1).toBe(0);
  });

  it('handles text with non-ASCII characters', () => {
    const text = 'Nach Updates suchen \u2013 \u00fcberpr\u00fcfen \u{1F680}';
    const result = replaceStringResource(sample(), 'label_internal', text);
    expect(readStringValues(result.arsc, 'label_internal')).toEqual(Array(5).fill(text));
  });

  it('refuses a resource that does not exist', () => {
    expect(() => replaceStringResource(sample(), 'missing', TEXT)).toThrow(/not found/);
  });

  it('refuses a resource whose value is not a string in every configuration', () => {
    // A string-type entry that holds a colour.
    expect(() => replaceStringResource(sample(), 'some_color', TEXT)).toThrow(/not a plain string/);
  });
});
