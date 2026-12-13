package com.mok.buylist.cloud

import org.junit.Assert.*
import org.junit.Test

class CloudDirectoryTest {
    private val group = CloudGroup("group", "Group", "owner")
    private val shared = CloudList("shared", "Shared", null, group.id, 0)
    private val personal = CloudList("personal", "Personal", "owner", null, 0)
    private fun directory(id: String, admin: Boolean = false, active: Boolean = true) =
        CloudDirectory(
            me = CloudPerson(id, id, admin, active),
            groups = listOf(group),
            lists = listOf(shared, personal),
            members = listOf(CloudMember(group.id, "member"))
        )

    @Test fun ownerCanManageListsAndGroup() {
        val d = directory("owner")
        assertTrue(d.manages(group))
        assertTrue(d.manages(shared))
        assertTrue(d.manages(personal))
        assertTrue(d.participates(group))
    }

    @Test fun primaryPersonalListCanBeRenamedButNeverRemoved() {
        val primary = personal.copy(isPrimary = true, name = "Переименован")
        val extra = personal.copy(id = "extra")
        for (d in listOf(directory("owner"), directory("admin", admin = true))) {
            assertTrue(d.manages(primary))
            assertFalse(d.canRemove(primary))
            assertTrue(d.canRemove(extra))
        }
    }

    @Test fun memberCanManageSharedButNotPersonalLists() {
        val d = directory("member")
        assertTrue(d.participates(group))
        assertFalse(d.manages(group))
        assertTrue(d.manages(shared))
        assertFalse(d.manages(personal))
    }

    @Test fun administratorManagesMetadataWithoutContentAccess() {
        val d = directory("admin", admin = true)
        assertTrue(d.manages(group))
        assertTrue(d.manages(shared))
        assertTrue(d.manages(personal))
        assertFalse(d.canOpen(shared))
        assertFalse(d.canOpen(personal))
        assertTrue(d.accessibleLists.isEmpty())
        assertFalse(d.participates(group))
    }

    @Test fun outsiderAndDisabledUsersCannotManageOrParticipate() {
        for (d in listOf(directory("outsider"), directory("owner", active = false),
            directory("member", active = false), directory("admin", admin = true, active = false),
            CloudDirectory())) {
            assertFalse(d.manages(group))
            assertFalse(d.manages(shared))
            assertFalse(d.manages(personal))
            assertFalse(d.participates(group))
        }
    }

    @Test fun restrictedRosterRetainsOwnerAndSelfWithoutRevokingShoppingAccess() {
        val hidden = shared.copy(membersVisibility = "admin_only")
        val d = directory("member").copy(
            people = listOf(CloudPerson("other", "Other", false, true),
                CloudPerson("member", "Member", false, true),
                CloudPerson("owner", "Owner", false, true)),
            lists = listOf(hidden, shared.copy(id = "second")),
            members = listOf(CloudMember(group.id, "member"), CloudMember(group.id, "other"))
        )
        assertEquals(listOf("owner", "member"), d.visibleMembers(group, hidden).map { it.id })
        assertEquals(listOf("owner", "member", "other"), d.visibleMembers(group, shared).map { it.id })
        assertEquals(listOf("owner", "member"), d.visibleMembers(group).map { it.id })
        assertTrue(d.manages(hidden))
        assertFalse(d.canEditMemberVisibility(group.id))
        val owner = d.copy(me = d.people.first { it.id == "owner" })
        assertTrue(owner.canEditMemberVisibility(group.id))
        assertEquals(3, owner.visibleMembers(group, hidden).size)
        assertEquals(1, owner.visibleMembers(group, hidden).count { it.id == "owner" })
    }

    @Test fun v3CutoverRequiresOwnerOrAdministratorWithContentAccess() {
        assertTrue(directory("owner").canActivateListV3(personal))
        assertTrue(directory("owner").canActivateListV3(shared))
        assertFalse(directory("member").canActivateListV3(shared))
        assertTrue(directory("member", admin = true).canActivateListV3(shared))
        assertFalse(directory("admin", admin = true).canActivateListV3(personal))
        assertFalse(directory("owner", active = false).canActivateListV3(personal))
        assertFalse(directory("outsider").canActivateListV3(shared))
    }
}
