# A second enum with some of the same constant names: the editor's tool list (aweb in Photos 8.3.0). The tool
# must not be mistaken for the effect types.
.class public final enum LTool;
.super Ljava/lang/Enum;
.field public static final enum a:LTool;
.field public static final enum b:LTool;
.field public static final enum c:LTool;
.field public static final enum d:LTool;
.field public static final enum e:LTool;
.field public static final enum f:LTool;
.field public static final enum g:LTool;
.field public static final enum h:LTool;
.field public static final enum i:LTool;
.field public static final enum j:LTool;
.field public static final enum k:LTool;
.field public static final enum l:LTool;
.field public static final enum m:LTool;
.field public static final enum n:LTool;
.method private constructor <init>(Ljava/lang/String;I)V
    .registers 3
    invoke-direct {p0, p1, p2}, Ljava/lang/Enum;-><init>(Ljava/lang/String;I)V
    return-void
.end method
.method static constructor <clinit>()V
    .registers 4
    new-instance v0, LTool;
    const-string v1, "BLUE_TONE"
    const/16 v2, 0x0
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->a:LTool;
    new-instance v0, LTool;
    const-string v1, "SATURATION"
    const/16 v2, 0x1
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->b:LTool;
    new-instance v0, LTool;
    const-string v1, "CROP"
    const/16 v2, 0x2
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->c:LTool;
    new-instance v0, LTool;
    const-string v1, "MIRROR"
    const/16 v2, 0x3
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->d:LTool;
    new-instance v0, LTool;
    const-string v1, "ROTATE"
    const/16 v2, 0x4
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->e:LTool;
    new-instance v0, LTool;
    const-string v1, "BRIGHTNESS"
    const/16 v2, 0x5
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->f:LTool;
    new-instance v0, LTool;
    const-string v1, "CONTRAST"
    const/16 v2, 0x6
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->g:LTool;
    new-instance v0, LTool;
    const-string v1, "FILTERS"
    const/16 v2, 0x7
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->h:LTool;
    new-instance v0, LTool;
    const-string v1, "UNBLUR"
    const/16 v2, 0x8
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->i:LTool;
    new-instance v0, LTool;
    const-string v1, "MOVE"
    const/16 v2, 0x9
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->j:LTool;
    new-instance v0, LTool;
    const-string v1, "ERASE"
    const/16 v2, 0xa
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->k:LTool;
    new-instance v0, LTool;
    const-string v1, "TWEAK"
    const/16 v2, 0xb
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->l:LTool;
    new-instance v0, LTool;
    const-string v1, "FACE_RETOUCH"
    const/16 v2, 0xc
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->m:LTool;
    new-instance v0, LTool;
    const-string v1, "PORTRAIT_BLUR"
    const/16 v2, 0xd
    invoke-direct {v0, v1, v2}, LTool;-><init>(Ljava/lang/String;I)V
    sput-object v0, LTool;->n:LTool;
    return-void
.end method
