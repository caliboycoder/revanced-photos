# The enum of editor effect types (cqfl in Photos 8.3.0). R8 renames the constants to a, b, c but the
# static initializer still passes their names to the constructor.
.class public final enum LEffect;
.super Ljava/lang/Enum;
.field public static final enum a:LEffect;
.field public static final enum b:LEffect;
.field public static final enum c:LEffect;
.field public static final enum d:LEffect;
.field public static final enum e:LEffect;
.field public static final enum f:LEffect;
.field public static final enum g:LEffect;
.field public static final enum h:LEffect;
.field public static final enum i:LEffect;
.field public static final enum j:LEffect;
.field public static final enum k:LEffect;
.field public static final enum l:LEffect;
.field public static final enum m:LEffect;
.field public static final enum n:LEffect;
.method private constructor <init>(Ljava/lang/String;I)V
    .registers 3
    invoke-direct {p0, p1, p2}, Ljava/lang/Enum;-><init>(Ljava/lang/String;I)V
    return-void
.end method
.method static constructor <clinit>()V
    .registers 4
    new-instance v0, LEffect;
    const-string v1, "COMMON_LAYOUT"
    const/16 v2, 0x0
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->a:LEffect;
    new-instance v0, LEffect;
    const-string v1, "VIEWBOX"
    const/16 v2, 0x1
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->b:LEffect;
    new-instance v0, LEffect;
    const-string v1, "CROP_OVERLAY"
    const/16 v2, 0x2
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->c:LEffect;
    new-instance v0, LEffect;
    const-string v1, "PRESETS"
    const/16 v2, 0x3
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->d:LEffect;
    new-instance v0, LEffect;
    const-string v1, "COLOR"
    const/16 v2, 0x4
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->e:LEffect;
    new-instance v0, LEffect;
    const-string v1, "POP"
    const/16 v2, 0x5
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->f:LEffect;
    new-instance v0, LEffect;
    const-string v1, "DEPTH"
    const/16 v2, 0x6
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->g:LEffect;
    new-instance v0, LEffect;
    const-string v1, "MARKUP"
    const/16 v2, 0x7
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->h:LEffect;
    new-instance v0, LEffect;
    const-string v1, "UNBLUR"
    const/16 v2, 0x8
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->i:LEffect;
    new-instance v0, LEffect;
    const-string v1, "UDON"
    const/16 v2, 0x9
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->j:LEffect;
    new-instance v0, LEffect;
    const-string v1, "MOVE"
    const/16 v2, 0xa
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->k:LEffect;
    new-instance v0, LEffect;
    const-string v1, "ERASE"
    const/16 v2, 0xb
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->l:LEffect;
    new-instance v0, LEffect;
    const-string v1, "TWEAK"
    const/16 v2, 0xc
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->m:LEffect;
    new-instance v0, LEffect;
    const-string v1, "FACE_RETOUCH"
    const/16 v2, 0xd
    invoke-direct {v0, v1, v2}, LEffect;-><init>(Ljava/lang/String;I)V
    sput-object v0, LEffect;->n:LEffect;
    return-void
.end method
