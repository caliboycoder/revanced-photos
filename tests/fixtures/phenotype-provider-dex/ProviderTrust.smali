# Test fixture for fixPhenotypeProviderTrust. Assembled into tests/fixtures/phenotype-provider.dex;
# see README.md.
#
# `isTrusted` mirrors the instruction shape of Google's flag reader in Google Photos 8.3.0
# (Lcber;->b() in classes10.dex): the provider is trusted only when GmsCore is a system app.
#
#   boolean trusted = false;
#   if ("app.revanced.android.gms.phenotype".equals(authority)) {
#       ApplicationInfo gms = pm.getApplicationInfo("app.revanced.android.gms", 0);
#       if ((gms.flags & 0x81) != 0) trusted = true;      // FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP
#   }
#   return trusted;
.class public final Lfixture/ProviderTrust;
.super Ljava/lang/Object;

.method public static isTrusted(Landroid/content/Context;)Z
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
    and-int/lit16 v7, v7, 0x81
    if-eqz v7, :done
    move v6, v5
    :try_end
    .catch Landroid/content/pm/PackageManager$NameNotFoundException; {:try_start .. :try_end} :done
    :done
    return v6
.end method
