# settings-hook.dex fixture

`../settings-hook.dex` is assembled from the `.smali` files in this directory. The tests use it to run
`src/java/SettingsUpdateEntry.java` (through `src/core/updaterHook.ts`) against a DEX file produced by the
real smali assembler. The classes are a small model of the Photos 8.3.0 Settings code the tool targets,
written from the instruction shapes, not copied from Photos:

- `Row`: a row of the Settings list, built from a title string id, an icon id and four more objects.
- `Dest`: an enum of the destinations a row can have. `a` belongs to the ordinary row, `g` to the
  developer-only row, and nothing uses `i`, the constant the tool takes for the second row.
- `SettingsModel`: the static initializer builds two rows. `a` has ordinary ids. `r` has the ids of the
  developer-only row (title `0x7f1421c8`, icon `0x7f080398`), and its block relies on `v2` and `v4` (two null
  arguments of the constructor) that the block of `a` set, like the real list. `rows` lists them and adds `r`
  only behind a null check (`if-eqz`), like the real list. `plain` adds `r` with no check in front of it.
  `lookup` reads `r` and adds it to nothing, and must stay as it is.
- `Handler`: the click handler. It casts the destination to `Dest`, switches on its ordinal, and every case loads
  the class of an activity and jumps to one tail that returns it. Case 1 loads the class of `InternalActivity`.
- `InternalActivity`: the developer-only activity. It refers to itself, and the tool must leave that alone.
- `Other`: an unrelated class the default case loads.
  Regenerate it after editing the smali sources. Any smali 3.x assembler works; the Morphe CLI JAR that the
  pipeline downloads into `tools/` bundles one:

```bash
java -cp tools/morphe-cli.jar com.android.tools.smali.smali.Main \
  assemble -o tests/fixtures/settings-hook.dex tests/fixtures/settings-hook-dex
```

Some tests build a variant of the fixture, with one source file changed, to check that the tool writes nothing
when the code differs from what it expects.
