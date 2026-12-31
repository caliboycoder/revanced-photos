import { describe, it, expect } from 'vitest';
import fs from 'fs';
import os from 'os';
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
  readString,
  readTypeDescriptor,
} from '../../src/utils/dex.js';

const FIXTURES = path.join(__dirname, '..', 'fixtures');
const FIXTURE = path.join(FIXTURES, 'settings-hook.dex');
const FIXTURE_SOURCES = path.join(FIXTURES, 'settings-hook-dex');

/** The tool needs a JDK (it runs as a source file) and the JAR that bundles dexlib2. */
const canRunTool =
  spawnSync('javac', ['-version']).status === 0 && fs.existsSync(DEFAULT_MORPHE_CLI_JAR);

const OP_NOP = 0x00;
const OP_CONST = 0x14;
const OP_CONST_CLASS = 0x1c;
const OP_IF_NE = 0x33;
const OP_IF_EQZ = 0x38;
const OP_SGET_OBJECT = 0x62;
const OP_SPUT_OBJECT = 0x69;
const OP_INVOKE_INTERFACE = 0x72;
const OP_GOTO = 0x28;
const OP_GOTO_32 = 0x2a;
const OP_RETURN_OBJECT = 0x11;
const OP_INVOKE_VIRTUAL = 0x6e;

const SECOND_ACTIVITY = 'Ldev/revancedphotos/pixeltools/PixelSettingsActivity;';
const ARGS: SettingsHookArgs = {
  activityType: 'Ldev/revancedphotos/updater/UpdateActivity;',
  oldActivityType: 'Lcom/google/android/apps/photos/settings/InternalActivity;',
  titleRes: 0x7f1421c8,
  iconRes: 0x7f080398,
  newIconRes: 0x7f0802da,
  secondActivityType: SECOND_ACTIVITY,
  secondTitleRes: 0x7f140108,
  secondIconRes: 0x7f0803d9,
};

interface Seen {
  opcode: number;
  /**
   * 32-bit literal of a `const`, the type descriptor of a `const-class`, `Lowner;->name:type` of the
   * field of an `sget-object` or `sput-object`, or the opcode of the instruction a `goto`, `goto/32` or
   * `if-ne` jumps to.
   */
  value?: number | string;
}

/** `Lowner;->name:type` of a field id. The reader of the DEX helpers has no field accessor. */
function readFieldRef(dex: Buffer, fieldIdx: number): string {
  const header = readDexHeader(dex);
  const at = dex.readUInt32LE(0x54) + fieldIdx * 8;
  const owner = readTypeDescriptor(dex, header, dex.readUInt16LE(at));
  const type = readTypeDescriptor(dex, header, dex.readUInt16LE(at + 2));
  return `${owner}->${readString(dex, header, dex.readUInt32LE(at + 4))}:${type}`;
}

/** The instructions of one method, with the operand that matters for the opcodes the tests look at. */
function instructions(dex: Buffer, className: string, methodName: string): Seen[] {
  const header = readDexHeader(dex);
  for (const code of iterateCodeItems(dex, header)) {
    const owner = readMethodRef(dex, header, code.methodIdx);
    if (owner.classDescriptor !== className || owner.name !== methodName) continue;
    const decoded = decodeInstructions(dex, code);
    const opcodeAt = new Map(decoded.map((insn) => [insn.pc, insn.opcode]));
    const jumpTo = (pc: number, offset: number): number => {
      const target = opcodeAt.get(pc + offset);
      if (target === undefined)
        throw new Error(`jump from ${pc} by ${offset} lands inside an instruction`);
      return target;
    };
    const signed16 = (unit: number) => (unit << 16) >> 16;
    return decoded.map((insn) => {
      if (insn.opcode === OP_IF_NE) {
        return {
          opcode: insn.opcode,
          value: jumpTo(insn.pc, signed16(readCodeUnit(dex, code, insn.pc, 1))),
        };
      }
      if (insn.opcode === OP_GOTO) {
        return {
          opcode: insn.opcode,
          value: jumpTo(insn.pc, (readCodeUnit(dex, code, insn.pc, 0) << 16) >> 24),
        };
      }
      if (insn.opcode === OP_GOTO_32) {
        const offset =
          readCodeUnit(dex, code, insn.pc, 1) | (readCodeUnit(dex, code, insn.pc, 2) << 16);
        return { opcode: insn.opcode, value: jumpTo(insn.pc, offset) };
      }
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
      if (insn.opcode === OP_SGET_OBJECT || insn.opcode === OP_SPUT_OBJECT) {
        return {
          opcode: insn.opcode,
          value: readFieldRef(dex, readCodeUnit(dex, code, insn.pc, 1)),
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
const reads = (seen: Seen[]) => seen.filter((s) => s.opcode === OP_SGET_OBJECT).map((s) => s.value);
const writes = (seen: Seen[]) =>
  seen.filter((s) => s.opcode === OP_SPUT_OBJECT).map((s) => s.value);
const count = (seen: Seen[], opcode: number) => seen.filter((s) => s.opcode === opcode).length;

/**
 * Assembles the fixture's smali sources after `edit` has changed them, for the tests that need the code
 * to be a little different (for example, one more reader of an enum constant).
 */
function assembleVariant(edit: (files: Map<string, string>) => void): Buffer {
  const work = fs.mkdtempSync(path.join(os.tmpdir(), 'settings-hook-variant-'));
  try {
    const files = new Map<string, string>();
    for (const name of fs.readdirSync(FIXTURE_SOURCES)) {
      if (name.endsWith('.smali')) {
        files.set(name, fs.readFileSync(path.join(FIXTURE_SOURCES, name), 'utf8'));
      }
    }
    edit(files);
    for (const [name, text] of files) fs.writeFileSync(path.join(work, name), text);
    const out = path.join(work, 'variant.dex');
    const run = spawnSync(
      'java',
      [
        '-cp',
        DEFAULT_MORPHE_CLI_JAR,
        'com.android.tools.smali.smali.Main',
        'assemble',
        '-o',
        out,
        work,
      ],
      { encoding: 'utf8' },
    );
    if (run.status !== 0) throw new Error(`smali failed: ${run.stdout}${run.stderr}`);
    return fs.readFileSync(out);
  } finally {
    fs.rmSync(work, { recursive: true, force: true });
  }
}

function replaceOnce(text: string | undefined, from: string, to: string): string {
  if (text === undefined || !text.includes(from)) throw new Error(`"${from}" not in the fixture`);
  return text.replace(from, to);
}

describe('hookSettingsEntry', () => {
  it.skipIf(!canRunTool)(
    'reuses the developer-only row, and builds, lists and opens a second row below it',
    async () => {
      const input = fs.readFileSync(FIXTURE);
      const result = await hookSettingsEntry(new Map([['classes.dex', input]]), ARGS);
      expect(result.patched).toBe(true);
      expect(result.changes).toEqual(
        expect.arrayContaining([
          { handler: 'LHandler;->open', dex: 'classes.dex' },
          { dispatch: 'LHandler;->open', dex: 'classes.dex' },
          { row: 'LSettingsModel;-><clinit>', dex: 'classes.dex' },
          { listing: 'LSettingsModel;->rows', dex: 'classes.dex' },
          { listing: 'LSettingsModel;->plain', dex: 'classes.dex' },
          { guard: 'LSettingsModel;->rows', dex: 'classes.dex' },
        ]),
      );
      expect(result.notes).toEqual([]);
      const output = result.entries.get('classes.dex')!;
      expect(output.readUInt32LE(8)).toBe(adler32(output.subarray(12)));

      // The initializer: the first row has its new icon and everything else it had. The second row is
      // built after it from the same instructions, with its own icon and title, the destination that no
      // row used, and a new field of its own.
      const initial = constants(instructions(input, 'LSettingsModel;', '<clinit>'));
      const hooked = constants(instructions(output, 'LSettingsModel;', '<clinit>'));
      expect(initial).toContain(0x7f080398);
      expect(hooked.slice(0, initial.length)).not.toContain(0x7f080398);
      expect(
        hooked.slice(0, initial.length).map((v) => (v === 0x7f0802da ? 0x7f080398 : v)),
      ).toEqual(initial);
      expect(hooked.slice(initial.length)).toEqual([0x7f0803d9, 0x7f140108]);
      expect(hooked).toContain(0x7f1421c8);
      expect(hooked).toContain(0x7f080100);
      const initOps = instructions(input, 'LSettingsModel;', '<clinit>');
      const hookedOps = instructions(output, 'LSettingsModel;', '<clinit>');
      expect(reads(initOps)).toEqual(['LDest;->a:LDest;', 'LDest;->g:LDest;']);
      expect(reads(hookedOps)).toEqual([
        'LDest;->a:LDest;',
        'LDest;->g:LDest;',
        'LDest;->i:LDest;',
      ]);
      expect(writes(initOps)).toEqual(['LSettingsModel;->a:LRow;', 'LSettingsModel;->r:LRow;']);
      expect(writes(hookedOps)).toEqual([
        'LSettingsModel;->a:LRow;',
        'LSettingsModel;->r:LRow;',
        'LSettingsModel;->revancedPhotosPixelSettingsRow:LRow;',
      ]);
      // The copy has the instructions of the block it copies: 9 of them in the fixture, one return after it.
      expect(hookedOps).toHaveLength(initOps.length + 9);

      // Where the first row is added, the null check in front of it is gone and the second row is added
      // right after. A read of the row that adds nothing to a list stays as it was.
      const rowsBefore = instructions(input, 'LSettingsModel;', 'rows');
      const rowsAfter = instructions(output, 'LSettingsModel;', 'rows');
      expect(count(rowsBefore, OP_IF_EQZ)).toBe(1);
      expect(count(rowsAfter, OP_IF_EQZ)).toBe(0);
      expect(count(rowsAfter, OP_NOP)).toBe(1);
      expect(rowsAfter).toHaveLength(rowsBefore.length + 2);
      expect(reads(rowsAfter)).toEqual([
        'LSettingsModel;->a:LRow;',
        'LSettingsModel;->r:LRow;',
        'LSettingsModel;->revancedPhotosPixelSettingsRow:LRow;',
      ]);
      expect(count(rowsAfter, OP_INVOKE_INTERFACE)).toBe(3);
      const plainBefore = instructions(input, 'LSettingsModel;', 'plain');
      const plainAfter = instructions(output, 'LSettingsModel;', 'plain');
      expect(plainAfter).toHaveLength(plainBefore.length + 2);
      expect(count(plainAfter, OP_NOP)).toBe(0);
      expect(reads(plainAfter)).toEqual([
        'LSettingsModel;->r:LRow;',
        'LSettingsModel;->revancedPhotosPixelSettingsRow:LRow;',
      ]);
      expect(instructions(output, 'LSettingsModel;', 'lookup')).toEqual(
        instructions(input, 'LSettingsModel;', 'lookup'),
      );

      // The handler: the case of the developer-only activity loads the updater's activity, and the
      // unused destination is sent to the second activity before the ordinal is looked at.
      const handlerBefore = instructions(input, 'LHandler;', 'open');
      const handlerAfter = instructions(output, 'LHandler;', 'open');
      expect(classes(handlerBefore)).toEqual([
        'LOther;',
        'Lcom/google/android/apps/photos/settings/InternalActivity;',
      ]);
      expect(classes(handlerAfter)).toEqual([
        SECOND_ACTIVITY,
        'LOther;',
        'Ldev/revancedphotos/updater/UpdateActivity;',
      ]);
      expect(reads(handlerAfter)).toEqual(['LDest;->i:LDest;']);
      // Other destinations skip the new code and go on to read the ordinal. The new case ends where every
      // other case ends: on the instruction after the cases, which returns the class.
      expect(handlerAfter.filter((s) => s.opcode === OP_IF_NE).map((s) => s.value)).toEqual([
        OP_INVOKE_VIRTUAL,
      ]);
      expect(handlerAfter.filter((s) => s.opcode === OP_GOTO_32).map((s) => s.value)).toEqual([
        OP_RETURN_OBJECT,
      ]);
      expect(handlerAfter.filter((s) => s.opcode === OP_GOTO).map((s) => s.value)).toEqual(
        handlerBefore.filter((s) => s.opcode === OP_GOTO).map((s) => s.value),
      );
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

  it.skipIf(!canRunTool)(
    'writes nothing when code already loads the string of the second title',
    async () => {
      const input = fs.readFileSync(FIXTURE);
      // 0x7f142100 is the title of the other row of the fixture.
      const result = await hookSettingsEntry(new Map([['classes.dex', input]]), {
        ...ARGS,
        secondTitleRes: 0x7f142100,
      });
      expect(result.patched).toBe(false);
      expect(result.entries.size).toBe(0);
      expect(result.notes).toEqual(['second row: its title string is used by code (1 places)']);
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'writes nothing when every destination of the enum is in use',
    async () => {
      const variant = assembleVariant((files) => {
        files.set(
          'Other.smali',
          `${files.get('Other.smali')}
.method public static use()LDest;
    .registers 1
    sget-object v0, LDest;->i:LDest;
    return-object v0
.end method
`,
        );
      });
      const result = await hookSettingsEntry(new Map([['classes.dex', variant]]), ARGS);
      expect(result.patched).toBe(false);
      expect(result.entries.size).toBe(0);
      expect(result.notes).toEqual(['second row: every destination of LDest; is in use']);
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'writes nothing when the handler does not read the ordinal of the destination as expected',
    async () => {
      const variant = assembleVariant((files) => {
        files.set(
          'Handler.smali',
          replaceOnce(
            files.get('Handler.smali'),
            'invoke-virtual {p0}, LDest;->ordinal()I\n    move-result v0',
            'invoke-virtual {p0}, LDest;->hashCode()I\n    move-result v0',
          ),
        );
      });
      const result = await hookSettingsEntry(new Map([['classes.dex', variant]]), ARGS);
      expect(result.patched).toBe(false);
      expect(result.entries.size).toBe(0);
      expect(result.notes[0]).toContain('does not read the ordinal');
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'writes nothing when the block that builds the row reads a register before it sets it',
    async () => {
      // The block would give another row the second time it runs: v1 is read first, and set after that.
      const variant = assembleVariant((files) => {
        files.set(
          'SettingsModel.smali',
          replaceOnce(
            files.get('SettingsModel.smali'),
            `const v1, 0x7f080398
    invoke-static {v1}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;
    move-result-object v3`,
            `invoke-static {v1}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;
    move-result-object v3
    const v1, 0x7f080398`,
          ),
        );
      });
      const result = await hookSettingsEntry(new Map([['classes.dex', variant]]), ARGS);
      expect(result.patched).toBe(false);
      expect(result.entries.size).toBe(0);
      expect(result.notes).toEqual([
        'settings row: the code that builds it reads v1 before it sets it',
      ]);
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
