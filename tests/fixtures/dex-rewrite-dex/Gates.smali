# Feature switches in a static initializer, like axfk and avwf in Photos 8.3.0. The first two names are
# switched on by the tool; the third is not on its list and must stay as it is.
.class public final LGates;
.super Ljava/lang/Object;
.field public static final unblur:LGateFlag;
.field public static final eraser:LGateFlag;
.field public static final other:LGateFlag;
.method static constructor <clinit>()V
    .registers 4
    const-string v0, "debug.photos.p_editr.unblur"
    invoke-static {v0}, LGateBuilder;->create(Ljava/lang/String;)LGateBuilder;
    move-result-object v0
    new-instance v1, LGateSupplier;
    const/4 v2, 0x6
    invoke-direct {v1, v2}, LGateSupplier;-><init>(I)V
    invoke-virtual {v0, v1}, LGateBuilder;->i(Ljava/util/function/BooleanSupplier;)LGateFlag;
    move-result-object v0
    sput-object v0, LGates;->unblur:LGateFlag;
    const-string v0, "debug.photos.magic_eraser_on_3gb_devices"
    invoke-static {v0}, LGateBuilder;->create(Ljava/lang/String;)LGateBuilder;
    move-result-object v0
    new-instance v1, LGateSupplier;
    const/4 v2, 0x3
    invoke-direct {v1, v2}, LGateSupplier;-><init>(I)V
    invoke-virtual {v0, v1}, LGateBuilder;->i(Ljava/util/function/BooleanSupplier;)LGateFlag;
    move-result-object v0
    sput-object v0, LGates;->eraser:LGateFlag;
    const-string v0, "debug.photos.something_else"
    invoke-static {v0}, LGateBuilder;->create(Ljava/lang/String;)LGateBuilder;
    move-result-object v0
    new-instance v1, LGateSupplier;
    const/4 v2, 0x1
    invoke-direct {v1, v2}, LGateSupplier;-><init>(I)V
    invoke-virtual {v0, v1}, LGateBuilder;->i(Ljava/util/function/BooleanSupplier;)LGateFlag;
    move-result-object v0
    sput-object v0, LGates;->other:LGateFlag;
    return-void
.end method
