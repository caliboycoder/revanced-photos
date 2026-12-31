.class public final enum LDest;
.super Ljava/lang/Enum;
# The destinations of the Settings rows, an enum like the one the Photos click handler switches on. `a` is the
# destination of the ordinary row, `g` the one of the developer-only row ("Internal"), and no row uses `i`.
.field public static final enum a:LDest;
.field public static final enum g:LDest;
.field public static final enum i:LDest;
.method static constructor <clinit>()V
    .registers 3
    new-instance v0, LDest;
    const-string v1, "Backup"
    const/4 v2, 0x0
    invoke-direct {v0, v1, v2}, LDest;-><init>(Ljava/lang/String;I)V
    sput-object v0, LDest;->a:LDest;
    new-instance v0, LDest;
    const-string v1, "Internal"
    const/4 v2, 0x1
    invoke-direct {v0, v1, v2}, LDest;-><init>(Ljava/lang/String;I)V
    sput-object v0, LDest;->g:LDest;
    new-instance v0, LDest;
    const-string v1, "DogfoodFeedback"
    const/4 v2, 0x2
    invoke-direct {v0, v1, v2}, LDest;-><init>(Ljava/lang/String;I)V
    sput-object v0, LDest;->i:LDest;
    return-void
.end method
.method private constructor <init>(Ljava/lang/String;I)V
    .registers 3
    invoke-direct {p0, p1, p2}, Ljava/lang/Enum;-><init>(Ljava/lang/String;I)V
    return-void
.end method
