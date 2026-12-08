# Test fixture for fixMddOwnerPackage: methods that must stay untouched.
# Assembled into tests/fixtures/mdd-owner.dex; see README.md.
.class public final Lfixture/OwnerNegative;
.super Ljava/lang/Object;

# The same owner check without the "wrong owner package" log message: not Mobile Data Download.
.method public static noLogMessage(Lfixture/Manager;Lfixture/Group;)Ljava/lang/Object;
    .registers 9
    const/4 v6, 0x2
    move-object v2, p0
    move-object v0, p1
    iget v3, v0, Lfixture/Group;->bits:I
    and-int/2addr v3, v6
    if-eqz v3, :set_owner
    iget-object v2, v2, Lfixture/Manager;->context:Landroid/content/Context;
    invoke-virtual {v2}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v3
    iget-object v4, v0, Lfixture/Group;->owner:Ljava/lang/String;
    invoke-virtual {v3, v4}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result v3
    if-nez v3, :accepted
    const/4 v0, 0x0
    return-object v0
    :set_owner
    iget-object v1, v2, Lfixture/Manager;->context:Landroid/content/Context;
    invoke-virtual {v1}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v1
    iput-object v1, v0, Lfixture/Group;->owner:Ljava/lang/String;
    :accepted
    iget-object v0, v0, Lfixture/Group;->owner:Ljava/lang/String;
    return-object v0
.end method

# Has the log message and the equals() test, but the branch before it is not a bit test of an
# "owner present" field (no and-int before the if-eqz).
.method public static noBitTest(Lfixture/Manager;Lfixture/Group;I)Ljava/lang/Object;
    .registers 9
    move-object v2, p0
    move-object v0, p1
    if-eqz p2, :set_owner
    iget-object v2, v2, Lfixture/Manager;->context:Landroid/content/Context;
    invoke-virtual {v2}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v3
    iget-object v4, v0, Lfixture/Group;->owner:Ljava/lang/String;
    invoke-virtual {v3, v4}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result v3
    if-nez v3, :accepted
    const-string v5, "%s: Added group = '%s' with wrong owner package: '%s' v.s. '%s' "
    const/4 v0, 0x0
    return-object v0
    :set_owner
    iget-object v1, v2, Lfixture/Manager;->context:Landroid/content/Context;
    invoke-virtual {v1}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v1
    iput-object v1, v0, Lfixture/Group;->owner:Ljava/lang/String;
    :accepted
    iget-object v0, v0, Lfixture/Group;->owner:Ljava/lang/String;
    return-object v0
.end method

# Has the log message, but compares with something other than getPackageName().
.method public static notPackageName(Lfixture/Manager;Lfixture/Group;)Ljava/lang/Object;
    .registers 9
    const/4 v6, 0x2
    move-object v2, p0
    move-object v0, p1
    iget v3, v0, Lfixture/Group;->bits:I
    and-int/2addr v3, v6
    if-eqz v3, :set_owner
    iget-object v3, v0, Lfixture/Group;->owner:Ljava/lang/String;
    iget-object v4, v0, Lfixture/Group;->owner:Ljava/lang/String;
    invoke-virtual {v3, v4}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result v3
    if-nez v3, :accepted
    const-string v5, "%s: Added group = '%s' with wrong owner package: '%s' v.s. '%s' "
    const/4 v0, 0x0
    return-object v0
    :set_owner
    iget-object v1, v2, Lfixture/Manager;->context:Landroid/content/Context;
    invoke-virtual {v1}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v1
    iput-object v1, v0, Lfixture/Group;->owner:Ljava/lang/String;
    :accepted
    iget-object v0, v0, Lfixture/Group;->owner:Ljava/lang/String;
    return-object v0
.end method
