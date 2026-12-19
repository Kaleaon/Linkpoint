package app.linkpoint.viewer.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GroupAdminUiContractTest {
    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun groupsScreenExposesFiveTabsWithScrollableTabRowAndAdminWiring() {
        val infoSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt").readText()
        assertTrue(infoSource.contains("ROLES"))
        assertTrue(infoSource.contains("BANS"))
        assertTrue(infoSource.contains("ThemedSegmentedSubViewBar("))
        assertTrue(infoSource.contains("scrollable = true"))
        assertTrue(infoSource.contains("group_tab_roles"))
        assertTrue(infoSource.contains("group_tab_bans"))
        assertTrue(infoSource.contains("groupRolesTabContent("))
        assertTrue(infoSource.contains("groupBansTabContent("))
        assertTrue(infoSource.contains("EditGroupInfoDialog("))
        assertTrue(infoSource.contains("CreateGroupDialog("))
        assertTrue(infoSource.contains("AssignMemberRolesDialog("))
    }

    @Test
    fun groupAdminPanelsGatesActionsOnGroupPowersAndUsesThemedControls() {
        val adminSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/GroupAdminPanels.kt").readText()
        assertTrue(adminSource.contains("GroupPowers.GROUP_BAN_ACCESS"))
        assertTrue(adminSource.contains("GroupPowers.ROLE_CREATE"))
        assertTrue(adminSource.contains("GroupPowers.ROLE_DELETE"))
        assertTrue(adminSource.contains("GroupPowers.ROLE_PROPERTIES"))
        assertTrue(adminSource.contains("GroupPowers.ROLE_ASSIGN_MEMBER"))
        assertTrue(adminSource.contains("GroupPowers.ROLE_REMOVE_MEMBER"))
        assertTrue(adminSource.contains("GroupPowers.ROLE_CHANGE_ACTIONS"))
        assertTrue(adminSource.contains("GroupPowers.GROUP_CHANGE_IDENTITY"))
        assertTrue(adminSource.contains("ThemedButton("))
        assertTrue(adminSource.contains("ThemedSwitchRow("))
        assertTrue(adminSource.contains("ThemedTextField("))
        assertTrue(adminSource.contains("ThemedToolPanel("))
        assertTrue(adminSource.contains("ThemedHudChip("))
        assertTrue(adminSource.contains("DeleteRoleConfirmDialog"))
        assertTrue(adminSource.contains("BanConfirmDialog"))
        assertTrue(adminSource.contains("group_create_confirm_button"))
        assertFalse(adminSource.contains("CircularProgressIndicator"))
    }
}
