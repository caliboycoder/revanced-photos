# dex-rewrite.dex fixture

`../dex-rewrite.dex` is assembled from the `.smali` files in this directory. The tests use it to
run `src/java/MddModelDefaults.java` (through `src/core/dexRewrite.ts`) against a DEX file produced
by the real smali assembler. The classes are a small model of the Photos 8.3.0 code the tool
targets, written from the instruction shapes, not copied from Photos:

- `Factory`, `Flag`, `FlagImpl`, `Parser`, `ManifestList`: the flag factory with its two read methods
  (`fromProvider` takes no default, `withDefault` takes one), a flag with one `String` field and an
  abstract parse method, and the message type of the group list.
- `Defaults`: a static initializer with twelve `withDefault(<flag id>, parser, <base64>)` calls. The
  base64 is a group definition whose first field is the group name. Two of the groups,
  `portrait_segmenter` and `sky_preprocessed3_image`, are among the groups the tool registers.
- `Populator`: `register` calls `fromProvider` twice and reads the list after the first call, like the
  populator in Photos. `single` calls it once and must stay untouched.
- `Effect`, `EffectSet`: an enum of editor effect types whose constants R8 renamed to `a`, `b`, ... (the
  static initializer still passes the names to the constructor) and a method that adds them to a set one
  statement at a time, some behind switches. The tool removes the statements for `MOVE` and `TWEAK`.
  `hasMove` reads the same constant and uses the result of the call; it must stay untouched.
- `Tool`, `ToolList`: a second enum with some of the same constant names, like the editor's tool list. It
  must not be mistaken for the effect types.
- `GateBuilder`, `GateFlag`, `GateSupplier`, `Gates`: three named feature switches in a static
  initializer. Two are on the tool's list; `debug.photos.something_else` is not and must stay as it is.

Regenerate it after editing the smali sources. Any smali 3.x assembler works; the Morphe CLI JAR that
the pipeline downloads into `tools/` bundles one:

```bash
java -cp tools/morphe-cli.jar com.android.tools.smali.smali.Main \
  assemble -o tests/fixtures/dex-rewrite.dex tests/fixtures/dex-rewrite-dex
```
