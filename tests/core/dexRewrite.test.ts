import { describe, it, expect } from 'vitest';
import fs from 'fs';
import path from 'path';
import { spawnSync } from 'child_process';
import {
  DEFAULT_MORPHE_CLI_JAR,
  DexRewriteError,
  DROPPED_EFFECTS,
  FORCED_GATES,
  MODEL_GROUPS,
  rewriteDexFiles,
} from '../../src/core/dexRewrite.js';
import { adler32 } from '../../src/utils/dexPatch.js';
import {
  decodeInstructions,
  formatMethodRef,
  iterateCodeItems,
  readCodeUnit,
  readDexHeader,
  readMethodRef,
} from '../../src/utils/dex.js';

const FIXTURES = path.join(__dirname, '..', 'fixtures');
const REWRITE_FIXTURE = path.join(FIXTURES, 'dex-rewrite.dex');
const UNRELATED_FIXTURE = path.join(FIXTURES, 'mdd-populator.dex');

const OP_INVOKE_VIRTUAL = 0x6e;
const OP_INVOKE_DIRECT = 0x70;
const OP_INVOKE_STATIC = 0x71;

/** The tool needs a JDK (it runs as a source file) and the JAR that bundles dexlib2. */
const canRunTool =
  spawnSync('javac', ['-version']).status === 0 && fs.existsSync(DEFAULT_MORPHE_CLI_JAR);

/** `invoke-*` targets of one method as `opcode Lclass;->name`, in code order. */
function invokes(dex: Buffer, className: string, methodName: string): string[] {
  const header = readDexHeader(dex);
  const out: string[] = [];
  for (const code of iterateCodeItems(dex, header)) {
    const owner = readMethodRef(dex, header, code.methodIdx);
    if (owner.classDescriptor !== className || owner.name !== methodName) continue;
    for (const insn of decodeInstructions(dex, code)) {
      if (![OP_INVOKE_VIRTUAL, OP_INVOKE_DIRECT, OP_INVOKE_STATIC].includes(insn.opcode)) continue;
      const target = readMethodRef(dex, header, readCodeUnit(dex, code, insn.pc, 1));
      out.push(`${insn.opcode.toString(16)} ${formatMethodRef(target)}`);
    }
  }
  return out;
}

describe('rewriteDexFiles', () => {
  it.skipIf(!canRunTool)(
    'redirects the populator to the compiled defaults and forces the gates on',
    async () => {
      const input = fs.readFileSync(REWRITE_FIXTURE);
      const result = await rewriteDexFiles(new Map([['classes.dex', input]]));

      expect(result.patched).toBe(true);
      expect(result.changes).toContainEqual({
        populator: 'LPopulator;->register',
        dex: 'classes.dex',
        groups: ['portrait_segmenter', 'sky_preprocessed3_image'],
        flagIds: ['3016', '4165'],
      });
      expect(result.changes).toContainEqual({
        gate: 'debug.photos.p_editr.unblur',
        in: 'LGates;-><clinit>',
        dex: 'classes.dex',
      });
      expect(result.changes).toContainEqual({
        gate: 'debug.photos.magic_eraser_on_3gb_devices',
        in: 'LGates;-><clinit>',
        dex: 'classes.dex',
      });
      // The fixture has no unblur-everywhere switch and defaults for only two of the groups.
      expect(result.notes).toContain('gate debug.photos.p_editr.unblr_all not found');
      expect(result.notes).toContain('populator: no compiled default for group buttercup');

      const output = result.entries.get('classes.dex')!;
      expect([...result.entries.keys()]).toEqual(['classes.dex']);
      expect(output.readUInt32LE(8)).toBe(adler32(output.subarray(12)));

      // Both group reads and the list read go through the helper.
      const register = invokes(output, 'LPopulator;', 'register');
      expect(register.filter((i) => i.startsWith('71 LmorpheMddDefaults;->flag'))).toHaveLength(2);
      expect(register.filter((i) => i.startsWith('71 LmorpheMddDefaults;->list'))).toHaveLength(1);
      expect(register.some((i) => i.includes('->fromProvider'))).toBe(false);
      // A method with a single read of the same kind is not a populator.
      expect(
        invokes(output, 'LPopulator;', 'single').some((i) => i.includes('->fromProvider')),
      ).toBe(true);

      // MOVE and TWEAK are removed from the set of supported effects: 13 adds become 11. The tool list enum
      // that shares their names and the membership check that uses the result stay as they are.
      expect(result.changes).toContainEqual({
        dropEffect: 'MOVE',
        in: 'LEffectSet;->build',
        dex: 'classes.dex',
      });
      expect(result.changes).toContainEqual({
        dropEffect: 'TWEAK',
        in: 'LEffectSet;->build',
        dex: 'classes.dex',
      });
      expect(
        invokes(output, 'LEffectSet;', 'build').filter((i) => i.includes('LEffectSet;->add')),
      ).toHaveLength(11);
      expect(
        invokes(output, 'LEffectSet;', 'hasMove').filter((i) => i.includes('->contains')),
      ).toHaveLength(1);

      // Each forced gate gets the always-true supplier; the unrelated gate does not.
      const clinit = invokes(output, 'LGates;', '<clinit>');
      expect(clinit.filter((i) => i.includes('LmorpheTrueSupplier;-><init>'))).toHaveLength(2);
      expect(clinit.filter((i) => i.includes('LGateSupplier;-><init>'))).toHaveLength(3);

      // Helper classes are defined in the output.
      const header = readDexHeader(output);
      expect(header.classDefsSize).toBe(readDexHeader(input).classDefsSize + 2);
      expect(output.includes(Buffer.from('LmorpheTrueSupplier;'))).toBe(true);
      expect(output.includes(Buffer.from('LmorpheMddDefaults;'))).toBe(true);
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'changes only what was asked for',
    async () => {
      const input = fs.readFileSync(REWRITE_FIXTURE);
      const result = await rewriteDexFiles(new Map([['classes.dex', input]]), {
        groups: ['sky_preprocessed3_image'],
        forceTrue: ['debug.photos.p_editr.unblur'],
        dropEffects: ['MOVE'],
      });
      expect(result.changes).toEqual([
        { gate: 'debug.photos.p_editr.unblur', in: 'LGates;-><clinit>', dex: 'classes.dex' },
        { dropEffect: 'MOVE', in: 'LEffectSet;->build', dex: 'classes.dex' },
        {
          populator: 'LPopulator;->register',
          dex: 'classes.dex',
          groups: ['sky_preprocessed3_image'],
          flagIds: ['4165'],
        },
      ]);
      const output = result.entries.get('classes.dex')!;
      const clinit = invokes(output, 'LGates;', '<clinit>');
      expect(clinit.filter((i) => i.includes('LmorpheTrueSupplier;-><init>'))).toHaveLength(1);
      expect(
        invokes(output, 'LEffectSet;', 'build').filter((i) => i.includes('LEffectSet;->add')),
      ).toHaveLength(12);
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'reports a DEX without the code it targets as unpatched',
    async () => {
      const result = await rewriteDexFiles(
        new Map([['classes.dex', fs.readFileSync(UNRELATED_FIXTURE)]]),
      );
      expect(result.patched).toBe(false);
      expect(result.changes).toEqual([]);
      expect(result.entries.size).toBe(0);
      expect(result.notes).toContain(
        'populator: no flag factory with compiled group defaults found',
      );
      for (const gate of FORCED_GATES) expect(result.notes).toContain(`gate ${gate} not found`);
      expect(result.notes.some((n) => n.startsWith('effects: '))).toBe(true);
    },
    120_000,
  );

  it('rejects names that are not DEX entries', async () => {
    await expect(
      rewriteDexFiles(new Map([['../evil.dex', Buffer.alloc(8)]]), {
        morpheCliJar: REWRITE_FIXTURE,
      }),
    ).rejects.toThrow(/Not a DEX entry name/);
  });

  it('fails clearly when the JAR is missing', async () => {
    await expect(
      rewriteDexFiles(new Map([['classes.dex', Buffer.alloc(8)]]), {
        morpheCliJar: path.join(FIXTURES, 'no-such.jar'),
      }),
    ).rejects.toThrow(DexRewriteError);
  });

  it('fails clearly when Java is missing', async () => {
    await expect(
      rewriteDexFiles(new Map([['classes.dex', Buffer.alloc(8)]]), {
        morpheCliJar: REWRITE_FIXTURE,
        javaBinary: path.join(FIXTURES, 'no-such-java'),
      }),
    ).rejects.toThrow(/Java was not found/);
  });

  it('lists the model groups and gates the build relies on', () => {
    expect(MODEL_GROUPS).toContain('portrait_segmenter');
    expect(FORCED_GATES).toContain('debug.photos.p_editr.unblur');
    expect(DROPPED_EFFECTS).toEqual(['MOVE', 'TWEAK']);
  });
});
