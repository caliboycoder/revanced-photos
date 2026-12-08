# Field holders for OwnerCheck.smali. Assembled into tests/fixtures/mdd-owner.dex.
.class public final Lfixture/Group;
.super Ljava/lang/Object;

.field public bits:I
.field public name:Ljava/lang/String;
.field public owner:Ljava/lang/String;

.method public constructor <init>()V
    .registers 1
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method
