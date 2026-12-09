# settings-hook.dex fixture

`../settings-hook.dex` is assembled from the `.smali` files in this directory. The tests use it to run
`src/java/SettingsUpdateEntry.java` (through `src/core/updaterHook.ts`) against a DEX file produced by the
real smali assembler. The classes are a small model of the Photos 8.3.0 Settings code the tool targets,
written from the instruction shapes, not copied from Photos:

- `Row`: a row of the Settings list, built from a title string id, an icon id and four more objects.
- `SettingsModel`: the static initializer builds two rows. `a` has ordinary ids. `r` has the ids of the
  developer-only row (title `0x7f1421c8`, icon `0x7f080398`). `rows` lists them and adds `r` only behind a
  null check (`if-eqz`), like the real list. `plain` reads `r` with no check in front of it and must stay
  as it is.
- `Handler`: a `packed-switch` whose case 1 loads the class of `InternalActivity`, like the click handler
  that starts the activity of a destination.
- `InternalActivity`: the developer-only activity. It refers to itself, and the tool must leave that alone.
- `Other`: an unrelated class the default case loads.

Regenerate it after editing the smali sources. Any smali 3.x assembler works; the Morphe CLI JAR that the
pipeline downloads into `tools/` bundles one:

```bash
java -cp tools/morphe-cli.jar com.android.tools.smali.smali.Main \
  assemble -o tests/fixtures/settings-hook.dex tests/fixtures/settings-hook-dex
```
