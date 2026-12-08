# Test fixture for fixPhenotypeProviderTrust: methods that must stay untouched.
# Assembled into tests/fixtures/phenotype-provider.dex; see README.md.
.class public final Lfixture/ProviderNegative;
.super Ljava/lang/Object;

# The same system-app test without the Phenotype provider authority: unrelated code.
.method public static noAuthority(Landroid/content/Context;)Z
    .registers 10
    const/4 v6, 0x0
    const/4 v5, 0x1
    invoke-virtual {p0}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
    move-result-object v7
    :try_start
    const-string v9, "app.revanced.android.gms"
    invoke-virtual {v7, v9, v6}, Landroid/content/pm/PackageManager;->getApplicationInfo(Ljava/lang/String;I)Landroid/content/pm/ApplicationInfo;
    move-result-object v7
    iget v7, v7, Landroid/content/pm/ApplicationInfo;->flags:I
    and-int/lit16 v7, v7, 0x81
    if-eqz v7, :done
    move v6, v5
    :try_end
    .catch Landroid/content/pm/PackageManager$NameNotFoundException; {:try_start .. :try_end} :done
    :done
    return v6
.end method

# A different mask (FLAG_SYSTEM only).
.method public static otherMask(Landroid/content/Context;)Z
    .registers 10
    const/4 v6, 0x0
    const/4 v5, 0x1
    const-string v0, "app.revanced.android.gms.phenotype"
    invoke-virtual {p0}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
    move-result-object v7
    :try_start
    const-string v9, "app.revanced.android.gms"
    invoke-virtual {v7, v9, v6}, Landroid/content/pm/PackageManager;->getApplicationInfo(Ljava/lang/String;I)Landroid/content/pm/ApplicationInfo;
    move-result-object v7
    iget v7, v7, Landroid/content/pm/ApplicationInfo;->flags:I
    and-int/lit16 v7, v7, 0x1
    if-eqz v7, :done
    move v6, v5
    :try_end
    .catch Landroid/content/pm/PackageManager$NameNotFoundException; {:try_start .. :try_end} :done
    :done
    return v6
.end method

# The 0x81 mask is applied to an int that does not come from getApplicationInfo().
.method public static notFromApplicationInfo(Landroid/content/Context;Lfixture/Holder;)Z
    .registers 10
    const/4 v6, 0x0
    const/4 v5, 0x1
    const-string v0, "app.revanced.android.gms.phenotype"
    invoke-virtual {p0}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
    move-result-object v1
    iget v7, p1, Lfixture/Holder;->flags:I
    and-int/lit16 v7, v7, 0x81
    if-eqz v7, :done
    move v6, v5
    :done
    return v6
.end method

# The masked value is not tested with if-eqz.
.method public static noZeroTest(Landroid/content/Context;)Z
    .registers 10
    const/4 v6, 0x0
    const-string v0, "app.revanced.android.gms.phenotype"
    invoke-virtual {p0}, Landroid/content/Context;->getPackageManager()Landroid/content/pm/PackageManager;
    move-result-object v7
    :try_start
    const-string v9, "app.revanced.android.gms"
    invoke-virtual {v7, v9, v6}, Landroid/content/pm/PackageManager;->getApplicationInfo(Ljava/lang/String;I)Landroid/content/pm/ApplicationInfo;
    move-result-object v7
    iget v7, v7, Landroid/content/pm/ApplicationInfo;->flags:I
    and-int/lit16 v7, v7, 0x81
    return v7
    :try_end
    .catch Landroid/content/pm/PackageManager$NameNotFoundException; {:try_start .. :try_end} :done
    :done
    return v6
.end method
