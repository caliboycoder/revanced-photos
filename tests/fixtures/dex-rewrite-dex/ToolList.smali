# Adds a few Tool constants one by one, fewer than a real set builder does.
.class public final LToolList;
.super Ljava/lang/Object;
.method public static fill(LEffectSet;)V
    .registers 3
    sget-object v0, LTool;->j:LTool;
    invoke-static {v0}, Ljava/util/Objects;->requireNonNull(Ljava/lang/Object;)Ljava/lang/Object;
    sget-object v0, LTool;->k:LTool;
    invoke-static {v0}, Ljava/util/Objects;->requireNonNull(Ljava/lang/Object;)Ljava/lang/Object;
    return-void
.end method
