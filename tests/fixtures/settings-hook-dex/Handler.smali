.class public final LHandler;
.super Ljava/lang/Object;
# Starts the activity of a destination, like the click handler of the Settings screen: the destination is cast to
# the enum, its ordinal is switched on, and every case loads the class of an activity and jumps to the same tail.
# Case 1 is the developer-only activity.
.method public static open(Ljava/lang/Object;)Ljava/lang/Class;
    .registers 5
    check-cast p0, LDest;
    invoke-virtual {p0}, LDest;->ordinal()I
    move-result v0
    packed-switch v0, :pswitch_data_0
    const-class v1, LOther;
    goto :tail
    :pswitch_0
    const-class v1, Lcom/google/android/apps/photos/settings/InternalActivity;
    goto :tail
    :tail
    return-object v1
    :pswitch_data_0
    .packed-switch 0x1
        :pswitch_0
    .end packed-switch
.end method
