# The one method that calls the flag factory's fromProvider twice: once for the list of groups and once
# for a group, like byap.a() in Photos 8.3.0. The list is read right after the first call.
.class public final LPopulator;
.super Ljava/lang/Object;
.method public constructor <init>()V
    .registers 1
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method
.method public final register(Ljava/lang/Object;)Ljava/lang/Object;
    .registers 7
    new-instance v0, LFactory;
    invoke-direct {v0}, LFactory;-><init>()V
    new-instance v1, LParser;
    invoke-direct {v1}, LParser;-><init>()V
    const-string v2, "3015"
    const/4 v3, 0x0
    invoke-virtual {v0, v2, v3, v1}, LFactory;->fromProvider(Ljava/lang/String;Ljava/lang/Object;LParser;)LFlag;
    move-result-object v2
    invoke-virtual {v2}, LFlag;->get()Ljava/lang/Object;
    move-result-object v2
    check-cast v2, LManifestList;
    const-string v4, "3016"
    invoke-virtual {v0, v4, v3, v1}, LFactory;->fromProvider(Ljava/lang/String;Ljava/lang/Object;LParser;)LFlag;
    move-result-object v4
    return-object v4
.end method
# Calls fromProvider once only: must stay untouched.
.method public final single()LFlag;
    .registers 5
    new-instance v0, LFactory;
    invoke-direct {v0}, LFactory;-><init>()V
    new-instance v1, LParser;
    invoke-direct {v1}, LParser;-><init>()V
    const-string v2, "3015"
    const/4 v3, 0x0
    invoke-virtual {v0, v2, v3, v1}, LFactory;->fromProvider(Ljava/lang/String;Ljava/lang/Object;LParser;)LFlag;
    move-result-object v2
    return-object v2
.end method
