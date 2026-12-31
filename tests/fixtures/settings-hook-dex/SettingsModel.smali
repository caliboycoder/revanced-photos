.class public final LSettingsModel;
.super Ljava/lang/Object;

# Two rows built in the static initializer, like the Settings screen of Photos. `a` is an ordinary row. `r` has the
# title and icon ids of the developer-only row (0x7f1421c8, 0x7f080398). Like in Photos, v2 and v4 (two of the null
# arguments of the constructor) are set once, in the first block, and the block of `r` relies on them.
.field static final a:LRow;
.field static final r:LRow;
.field private final v:Ljava/lang/Object;

.method static constructor <clinit>()V
    .registers 7

    new-instance v0, LRow;
    const v1, 0x7f080100
    invoke-static {v1}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;
    move-result-object v3
    sget-object v5, LDest;->a:LDest;
    const/4 v6, 0x0
    const v1, 0x7f142100
    const/4 v2, 0x0
    const/4 v4, 0x0
    invoke-direct/range {v0 .. v6}, LRow;-><init>(ILjava/lang/Object;Ljava/lang/Integer;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V
    sput-object v0, LSettingsModel;->a:LRow;

    new-instance v0, LRow;
    const v1, 0x7f080398
    invoke-static {v1}, Ljava/lang/Integer;->valueOf(I)Ljava/lang/Integer;
    move-result-object v3
    sget-object v5, LDest;->g:LDest;
    const/4 v6, 0x0
    const v1, 0x7f1421c8
    invoke-direct/range {v0 .. v6}, LRow;-><init>(ILjava/lang/Object;Ljava/lang/Integer;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V
    sput-object v0, LSettingsModel;->r:LRow;

    return-void
.end method

# Lists the rows. The developer-only row is added only when `v` is set, which it never is in a release build.
.method public final rows(Ljava/util/List;)V
    .registers 4

    sget-object v0, LSettingsModel;->a:LRow;
    invoke-interface {p1, v0}, Ljava/util/List;->add(Ljava/lang/Object;)Z

    iget-object v0, p0, LSettingsModel;->v:Ljava/lang/Object;
    check-cast v0, Ljava/lang/String;
    if-eqz v0, :skip
    sget-object v0, LSettingsModel;->r:LRow;
    invoke-interface {p1, v0}, Ljava/util/List;->add(Ljava/lang/Object;)Z
    :skip

    return-void
.end method

# Reads the row without a guard in front of it: nothing to remove here.
.method public final plain(Ljava/util/List;)V
    .registers 3
    sget-object v0, LSettingsModel;->r:LRow;
    invoke-interface {p1, v0}, Ljava/util/List;->add(Ljava/lang/Object;)Z
    return-void
.end method
# Reads the row for another purpose than listing it (no `List.add` after it): not a place to add the second row.
.method public final lookup()LRow;
    .registers 2
    sget-object v0, LSettingsModel;->r:LRow;
    return-object v0
.end method
