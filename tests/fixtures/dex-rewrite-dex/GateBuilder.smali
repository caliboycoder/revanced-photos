# Builds a named feature switch, like acgx.d(name).i(supplier) in Photos 8.3.0.
.class public final LGateBuilder;
.super Ljava/lang/Object;
.method public constructor <init>()V
    .registers 1
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method
.method public static create(Ljava/lang/String;)LGateBuilder;
    .registers 2
    new-instance v0, LGateBuilder;
    invoke-direct {v0}, LGateBuilder;-><init>()V
    return-object v0
.end method
.method public final i(Ljava/util/function/BooleanSupplier;)LGateFlag;
    .registers 3
    new-instance v0, LGateFlag;
    invoke-direct {v0, p1}, LGateFlag;-><init>(Ljava/util/function/BooleanSupplier;)V
    return-object v0
.end method
