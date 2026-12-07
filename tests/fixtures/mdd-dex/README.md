# mdd-populator.dex fixture

`../mdd-populator.dex` is assembled from the `.smali` files in this directory. The tests use it
to check `fixMddConfigNamespace` against a DEX file produced by the real smali assembler rather
than by the code under test.

Regenerate it after editing the smali sources. Any smali 3.x assembler works; the Morphe CLI
JAR that the pipeline downloads into `tools/` bundles one:

```bash
java -cp tools/morphe-cli.jar com.android.tools.smali.smali.Main \
  assemble -o tests/fixtures/mdd-populator.dex tests/fixtures/mdd-dex
```
