.class public final LRow;
.super Ljava/lang/Object;

# A row of the Settings list: a title string id, a subtitle, an icon id, and three more objects.
.field public final title:I
.field public final icon:Ljava/lang/Integer;

.method public constructor <init>(ILjava/lang/Object;Ljava/lang/Integer;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V
    .registers 7
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    iput p1, p0, LRow;->title:I
    iput-object p3, p0, LRow;->icon:Ljava/lang/Integer;
    return-void
.end method
