import { describe, it, expect } from 'vitest';
import fs from 'fs';
import path from 'path';
import { spawnSync } from 'child_process';
import { DEFAULT_MORPHE_CLI_JAR } from '../../src/core/dexRewrite.js';
import { hookSettingsEntry, SettingsHookArgs } from '../../src/core/updaterHook.js';
import { adler32 } from '../../src/utils/dexPatch.js';
import {
  decodeInstructions,
  iterateCodeItems,
  readCodeUnit,
  readDexHeader,
  readMethodRef,
  readTypeDescriptor,
} from '../../src/utils/dex.js';

const FIXTURE = path.join(__dirname, '..', 'fixtures', 'settings-hook.dex');

/** The tool needs a JDK (it runs as a source file) and the JAR that bundles dexlib2. */
const canRunTool =
  spawnSync('javac', ['-version']).status === 0 && fs.existsSync(DEFAULT_MORPHE_CLI_JAR);

const OP_NOP = 0x00;
const OP_CONST = 0x14;
const OP_CONST_CLASS = 0x1c;
const OP_IF_EQZ = 0x38;

const ARGS: SettingsHookArgs = {
  activityType: 'Ldev/revancedphotos/updater/UpdateActivity;',
  oldActivityType: 'Lcom/google/android/apps/photos/settings/InternalActivity;',
  titleRes: 0x7f1421c8,
  iconRes: 0x7f080398,
  newIconRes: 0x7f0802da,
};

interface Seen {
  opcode: number;
  /** 32-bit literal of a `const`, or the type descriptor of a `const-class`. */
  value?: number | string;
}

/** The instructions of one method, with the operand that matters for the opcodes the tests look at. */
function instructions(dex: Buffer, className: string, methodName: string): Seen[] {
  const header = readDexHeader(dex);
  for (const code of iterateCodeItems(dex, header)) {
    const owner = readMethodRef(dex, header, code.methodIdx);
    if (owner.classDescriptor !== className || owner.name !== methodName) continue;
    return decodeInstructions(dex, code).map((insn) => {
      if (insn.opcode === OP_CONST) {
        const literal =
          readCodeUnit(dex, code, insn.pc, 1) | (readCodeUnit(dex, code, insn.pc, 2) << 16);
        return { opcode: insn.opcode, value: literal >>> 0 };
      }
      if (insn.opcode === OP_CONST_CLASS) {
        return {
          opcode: insn.opcode,
          value: readTypeDescriptor(dex, header, readCodeUnit(dex, code, insn.pc, 1)),
        };
      }
      return { opcode: insn.opcode };
    });
  }
  throw new Error(`${className}->${methodName} not found`);
}

const constants = (seen: Seen[]) => seen.filter((s) => s.opcode === OP_CONST).map((s) => s.value);
const classes = (seen: Seen[]) =>
  seen.filter((s) => s.opcode === OP_CONST_CLASS).map((s) => s.value);

describe('hookSettingsEntry', () => {
  it.skipIf(!canRunTool)(
    'reuses the developer-only row: new icon, no null check, opens the updater',
    async () => {
      const input = fs.readFileSync(FIXTURE);
      const result = await hookSettingsEntry(new Map([['classes.dex', input]]), ARGS);
      expect(result.patched).toBe(true);
      expect(result.changes).toEqual(
        expect.arrayContaining([
          { handler: 'LHandler;->open', dex: 'classes.dex' },
          { row: 'LSettingsModel;-><clinit>', dex: 'classes.dex' },
          { guard: 'LSettingsModel;->rows', dex: 'classes.dex' },
        ]),
      );
      expect(result.notes).toEqual([]);
      const output = result.entries.get('classes.dex')!;
      expect(output.readUInt32LE(8)).toBe(adler32(output.subarray(12)));

      // Only the icon of the developer-only row changes; its title and the other row stay.
      const initial = constants(instructions(input, 'LSettingsModel;', '<clinit>'));
      const hooked = constants(instructions(output, 'LSettingsModel;', '<clinit>'));
      expect(initial).toContain(0x7f080398);
      expect(hooked).not.toContain(0x7f080398);
      expect(hooked.map((v) => (v === 0x7f0802da ? 0x7f080398 : v))).toEqual(initial);
      expect(hooked).toContain(0x7f1421c8);
      expect(hooked).toContain(0x7f080100);

      // The null check in front of the row read is gone; nothing else in `rows` changed.
      const before = instructions(input, 'LSettingsModel;', 'rows');
      const after = instructions(output, 'LSettingsModel;', 'rows');
      expect(before.filter((s) => s.opcode === OP_IF_EQZ)).toHaveLength(1);
      expect(after.filter((s) => s.opcode === OP_IF_EQZ)).toHaveLength(0);
      expect(after).toHaveLength(before.length);
      expect(after.filter((s) => s.opcode === OP_NOP)).toHaveLength(1);
      expect(instructions(output, 'LSettingsModel;', 'plain')).toEqual(
        instructions(input, 'LSettingsModel;', 'plain'),
      );

      // The handler's case now loads the updater's activity; its other class and the activity's own reference stay.
      expect(classes(instructions(input, 'LHandler;', 'open'))).toEqual([
        'LOther;',
        'Lcom/google/android/apps/photos/settings/InternalActivity;',
      ]);
      expect(classes(instructions(output, 'LHandler;', 'open'))).toEqual([
        'LOther;',
        'Ldev/revancedphotos/updater/UpdateActivity;',
      ]);
      expect(
        classes(
          instructions(
            output,
            'Lcom/google/android/apps/photos/settings/InternalActivity;',
            'self',
          ),
        ),
      ).toEqual(['Lcom/google/android/apps/photos/settings/InternalActivity;']);
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'writes nothing when the row is not in this DEX',
    async () => {
      const input = fs.readFileSync(FIXTURE);
      const result = await hookSettingsEntry(new Map([['classes.dex', input]]), {
        ...ARGS,
        titleRes: 0x7f142999,
      });
      expect(result.patched).toBe(false);
      expect(result.entries.size).toBe(0);
      expect(result.notes).toEqual(['settings row: not found']);
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'writes nothing when the handler that starts the activity is missing',
    async () => {
      const input = fs.readFileSync(FIXTURE);
      const result = await hookSettingsEntry(new Map([['classes.dex', input]]), {
        ...ARGS,
        oldActivityType: 'Lcom/google/android/apps/photos/settings/NoSuchActivity;',
      });
      expect(result.patched).toBe(false);
      expect(result.entries.size).toBe(0);
      expect(result.notes[0]).toContain('the handler that starts');
    },
    120_000,
  );

  it('rejects names that are not DEX entries', async () => {
    await expect(
      hookSettingsEntry(new Map([['evil.txt', Buffer.alloc(1)]]), ARGS, {
        morpheCliJar: process.execPath,
      }),
    ).rejects.toThrow('Not a DEX entry name');
  });
});
