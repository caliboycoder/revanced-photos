# Test fixture for fixMddConfigNamespace: methods that must stay untouched.
# Assembled into tests/fixtures/mdd-populator.dex; see tests/fixtures/mdd-dex/README.md.

.class public final Lfixture/Negative;
.super Ljava/lang/Object;

# The namespace expression without a numeric Phenotype flag name nearby.
.method public static noFlagName(Landroid/content/Context;Z)Ljava/lang/String;
    .registers 3
    if-eqz p1, :use_context
    const-string v0, "com.google.android.apps.photos"
    goto :done
    :use_context
    invoke-virtual {p0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v0
    :done
    const-string v1, "not-a-flag"
    return-object v0
.end method

# getPackageName() lands in a register that never holds the stock package literal.
.method public static otherRegister(Landroid/content/Context;)Ljava/lang/String;
    .registers 4
    const-string v0, "com.google.android.apps.photos"
    const-string v1, "3015"
    invoke-virtual {p0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v2
    invoke-virtual {v2, v0}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;
    move-result-object v2
    return-object v2
.end method

# getPackageName() whose result is discarded.
.method public static discarded(Landroid/content/Context;)Ljava/lang/String;
    .registers 3
    const-string v0, "com.google.android.apps.photos"
    const-string v1, "3015"
    invoke-virtual {p0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    return-object v0
.end method
