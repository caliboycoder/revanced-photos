# Test fixture for fixMddOwnerPackage. Assembled into tests/fixtures/mdd-owner.dex; see README.md.
#
# `add` mirrors the instruction shape of Mobile Data Download's addFileGroup in Google Photos
# 8.3.0 (Lbxuq;->a() in classes2.dex):
#
#   if ((group.bits & 2) != 0) {                         // the group declares an owner package
#       if (!context.getPackageName().equals(group.owner)) {
#           log("%s: Added group = '%s' with wrong owner package: ...");
#           return FALSE;                                // rejected
#       }
#   } else {
#       group.owner = context.getPackageName();          // owner stamped with this app's package
#   }
#   return group.owner;
.class public final Lfixture/OwnerCheck;
.super Ljava/lang/Object;

.method public static add(Lfixture/Manager;Lfixture/Group;)Ljava/lang/Object;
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
    const-string v5, "%s: Added group = '%s' with wrong owner package: '%s' v.s. '%s' "
    sget-object v0, Ljava/lang/Boolean;->FALSE:Ljava/lang/Boolean;
    return-object v0
    :set_owner
    iget-object v1, v2, Lfixture/Manager;->context:Landroid/content/Context;
    invoke-virtual {v1}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v1
    iput-object v1, v0, Lfixture/Group;->owner:Ljava/lang/String;
    iget v3, v0, Lfixture/Group;->bits:I
    or-int/2addr v3, v6
    iput v3, v0, Lfixture/Group;->bits:I
    :accepted
    iget-object v0, v0, Lfixture/Group;->owner:Ljava/lang/String;
    return-object v0
.end method
