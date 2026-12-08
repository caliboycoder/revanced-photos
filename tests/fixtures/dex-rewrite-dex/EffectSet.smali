# Builds the set of supported editor effects the way avnl.call() does in Photos 8.3.0: one
# `set.add(Effect.X)` statement per effect, some of them behind switches.
.class public final LEffectSet;
.super Ljava/lang/Object;
.method public constructor <init>()V
    .registers 1
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method
.method public final add(LEffect;)V
    .registers 2
    return-void
.end method
.method public final contains(LEffect;)Z
    .registers 3
    const/4 v0, 0x0
    return v0
.end method
# p1: the Magic Editor switch, p2: the eraser switch. MOVE (k) and TWEAK (m) are the effects to drop.
.method public static build(LEffectSet;ZZ)V
    .registers 5
    sget-object v0, LEffect;->a:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    sget-object v0, LEffect;->b:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    sget-object v0, LEffect;->c:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    sget-object v0, LEffect;->d:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    sget-object v0, LEffect;->e:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    sget-object v0, LEffect;->f:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    sget-object v0, LEffect;->g:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    sget-object v0, LEffect;->h:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    if-eqz p1, :skip_udon
    sget-object v0, LEffect;->j:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    sget-object v0, LEffect;->k:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    if-eqz p2, :skip_erase
    sget-object v0, LEffect;->l:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    :skip_erase
    sget-object v0, LEffect;->m:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    :skip_udon
    sget-object v0, LEffect;->n:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->add(LEffect;)V
    return-void
.end method
# Reads the same constant and uses the result: not a set builder, must stay untouched.
.method public static hasMove(LEffectSet;)Z
    .registers 3
    sget-object v0, LEffect;->k:LEffect;
    invoke-virtual {p0, v0}, LEffectSet;->contains(LEffect;)Z
    move-result v0
    return v0
.end method
