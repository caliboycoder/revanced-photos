# The flag factory. fromProvider reads a flag with no default (d in Photos 8.3.0); withDefault takes the
# compiled default as its third argument (i in Photos 8.3.0).
.class public final LFactory;
.super Ljava/lang/Object;
.method public constructor <init>()V
    .registers 1
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method
.method public final fromProvider(Ljava/lang/String;Ljava/lang/Object;LParser;)LFlag;
    .registers 5
    new-instance v0, LFlagImpl;
    invoke-direct {v0, p1, p2}, LFlagImpl;-><init>(Ljava/lang/String;Ljava/lang/Object;)V
    return-object v0
.end method
.method public final withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    .registers 5
    new-instance v0, LFlagImpl;
    invoke-direct {v0, p1, p3}, LFlagImpl;-><init>(Ljava/lang/String;Ljava/lang/Object;)V
    return-object v0
.end method
