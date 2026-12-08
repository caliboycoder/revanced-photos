# A configuration flag: a name, a value, and a way to parse a serialized value. Mirrors the shape of
# the flag class in Google Photos 8.3.0 (one String field, one abstract Object -> Object method).
.class public abstract LFlag;
.super Ljava/lang/Object;
.field public final name:Ljava/lang/String;
.field public final value:Ljava/lang/Object;
.method public constructor <init>(Ljava/lang/String;Ljava/lang/Object;)V
    .registers 3
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    iput-object p1, p0, LFlag;->name:Ljava/lang/String;
    iput-object p2, p0, LFlag;->value:Ljava/lang/Object;
    return-void
.end method
.method public abstract parse(Ljava/lang/Object;)Ljava/lang/Object;
.end method
.method public final get()Ljava/lang/Object;
    .registers 2
    iget-object v0, p0, LFlag;->value:Ljava/lang/Object;
    return-object v0
.end method
