# phenotype-provider.dex fixture

`../phenotype-provider.dex` is assembled from the `.smali` files in this directory. The tests use
it to check `fixPhenotypeProviderTrust` against a DEX file produced by the real smali assembler
rather than by the code under test. `ProviderTrust.smali` copies the instruction shape of the
system-app test in Google's flag reader in Google Photos 8.3.0; `Negative.smali` holds near
misses that must stay untouched.

Regenerate it after editing the smali sources. Any smali 3.x assembler works; the Morphe CLI
JAR that the pipeline downloads into `tools/` bundles one:

```bash
java -cp tools/morphe-cli.jar com.android.tools.smali.smali.Main \
  assemble -o tests/fixtures/phenotype-provider.dex tests/fixtures/phenotype-provider-dex
```
