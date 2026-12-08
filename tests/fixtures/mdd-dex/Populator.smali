# Test fixture for fixMddConfigNamespace. Assembled into tests/fixtures/mdd-populator.dex;
# see tests/fixtures/mdd-dex/README.md.
#
# Mirrors the MDD file-group populators in Google Photos 8.x (for example anwz.a() and
# anxf.a() in 8.3.0): a Phenotype flag name next to
#     isDogfood ? "com.google.android.apps.photos" : context.getPackageName()

.class public final Lfixture/Populator;
.super Ljava/lang/Object;

.field private final a:Landroid/content/Context;
.field private final b:Z

.method public constructor <init>(Landroid/content/Context;Z)V
    .registers 3
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    iput-object p1, p0, Lfixture/Populator;->a:Landroid/content/Context;
    iput-boolean p2, p0, Lfixture/Populator;->b:Z
    return-void
.end method

# One namespace expression, 35c invoke-virtual.
.method public final single()[Ljava/lang/String;
    .registers 5
    iget-boolean v0, p0, Lfixture/Populator;->b:Z
    if-eqz v0, :use_context
    const-string v0, "com.google.android.apps.photos"
    goto :done
    :use_context
    iget-object v0, p0, Lfixture/Populator;->a:Landroid/content/Context;
    invoke-virtual {v0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v0
    :done
    const-string v1, "3015"
    const/4 v2, 0x2
    new-array v2, v2, [Ljava/lang/String;
    const/4 v3, 0x0
    aput-object v1, v2, v3
    const/4 v3, 0x1
    aput-object v0, v2, v3
    return-object v2
.end method

# Two namespace expressions in one method, one of them through invoke-virtual/range and an
# 8-bit result register, plus switch and array payloads the decoder has to step over.
.method public final pair(I)[Ljava/lang/String;
    .registers 20
    # p0 is v18 here; field access needs a 4-bit register.
    move-object/from16 v7, p0
    iget-boolean v0, v7, Lfixture/Populator;->b:Z
    if-eqz v0, :first_context
    const-string v17, "com.google.android.apps.photos"
    goto :first_done
    :first_context
    iget-object v0, v7, Lfixture/Populator;->a:Landroid/content/Context;
    move-object/from16 v16, v0
    invoke-virtual/range {v16 .. v16}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v17
    :first_done
    const-string v1, "45419289"

    iget-boolean v0, v7, Lfixture/Populator;->b:Z
    if-eqz v0, :second_context
    const-string v2, "com.google.android.apps.photos"
    goto :second_done
    :second_context
    iget-object v0, v7, Lfixture/Populator;->a:Landroid/content/Context;
    invoke-virtual {v0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v2
    :second_done
    const-string v3, "45413976"

    packed-switch p1, :packed
    sparse-switch p1, :sparse
    const/4 v4, 0x3
    new-array v4, v4, [I
    fill-array-data v4, :array
    const-wide v5, 0x123456789abcdefL

    const/4 v4, 0x2
    new-array v4, v4, [Ljava/lang/String;
    const/4 v5, 0x0
    aput-object v17, v4, v5
    const/4 v5, 0x1
    aput-object v2, v4, v5
    return-object v4

    :case_a
    const/4 v4, 0x0
    return-object v4

    :case_b
    const/4 v4, 0x0
    return-object v4

    :packed
    .packed-switch 0x1
        :case_a
        :case_b
    .end packed-switch

    :sparse
    .sparse-switch
        0x10 -> :case_a
        0x2000 -> :case_b
    .end sparse-switch

    :array
    .array-data 4
        0x1
        0x2
        0x3
    .end array-data
.end method
