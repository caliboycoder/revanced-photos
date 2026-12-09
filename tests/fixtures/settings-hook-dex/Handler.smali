.class public final LHandler;
.super Ljava/lang/Object;

# Starts the activity of a destination: the switch of the click handler, with the class of the developer-only
# activity as one case.
.method public static open(I)Ljava/lang/Class;
    .registers 3

    packed-switch p0, :pswitch_data_0

    const-class v0, LOther;
    return-object v0

    :pswitch_0
    const-class v0, Lcom/google/android/apps/photos/settings/InternalActivity;
    return-object v0

    :pswitch_data_0
    .packed-switch 0x1
        :pswitch_0
    .end packed-switch
.end method
