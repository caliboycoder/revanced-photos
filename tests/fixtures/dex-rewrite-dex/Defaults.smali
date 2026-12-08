# Compiled defaults of the model groups, as in cuos.<clinit> of Photos 8.3.0: each call passes a numeric
# flag id and the base64 of a DataFileGroup whose first field is the group name.
.class public final LDefaults;
.super Ljava/lang/Object;
.field public static f0:LFlag;
.field public static f1:LFlag;
.field public static f2:LFlag;
.field public static f3:LFlag;
.field public static f4:LFlag;
.field public static f5:LFlag;
.field public static f6:LFlag;
.field public static f7:LFlag;
.field public static f8:LFlag;
.field public static f9:LFlag;
.field public static f10:LFlag;
.field public static f11:LFlag;
.method static constructor <clinit>()V
    .registers 5
    new-instance v0, LFactory;
    invoke-direct {v0}, LFactory;-><init>()V
    new-instance v1, LParser;
    invoke-direct {v1}, LParser;-><init>()V
    const-string v2, "3016"
    const-string v3, "ChJwb3J0cmFpdF9zZWdtZW50ZXIQAQ=="
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f0:LFlag;
    const-string v2, "4165"
    const-string v3, "Chdza3lfcHJlcHJvY2Vzc2VkM19pbWFnZRAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f1:LFlag;
    const-string v2, "50000"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfMBAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f2:LFlag;
    const-string v2, "50001"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfMRAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f3:LFlag;
    const-string v2, "50002"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfMhAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f4:LFlag;
    const-string v2, "50003"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfMxAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f5:LFlag;
    const-string v2, "50004"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfNBAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f6:LFlag;
    const-string v2, "50005"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfNRAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f7:LFlag;
    const-string v2, "50006"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfNhAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f8:LFlag;
    const-string v2, "50007"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfNxAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f9:LFlag;
    const-string v2, "50008"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfOBAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f10:LFlag;
    const-string v2, "50009"
    const-string v3, "Cg5maWxsZXJfZ3JvdXBfORAB"
    invoke-virtual {v0, v2, v1, v3}, LFactory;->withDefault(Ljava/lang/String;LParser;Ljava/lang/String;)LFlag;
    move-result-object v4
    sput-object v4, LDefaults;->f11:LFlag;
    return-void
.end method
