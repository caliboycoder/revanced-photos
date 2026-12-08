# A rollout switch that is off for this client.
.class public final LGateSupplier;
.super Ljava/lang/Object;
.implements Ljava/util/function/BooleanSupplier;
.field private final mode:I
.method public constructor <init>(I)V
    .registers 3
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    iput p1, p0, LGateSupplier;->mode:I
    return-void
.end method
.method public getAsBoolean()Z
    .registers 2
    const/4 v0, 0x0
    return v0
.end method
