package com.battlesbudz.jarvis.v2.recipes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AppUserControlsTest {
    @Test fun mainScreenDeviceDefersAppUserControlConstruction() {
        val device = MainScreenRecipeDevice(android.content.ContextWrapper(null))
        try {
            assertFalse(device.appUserControlsInitializedForTest())
        } finally {
            device.close()
        }
    }

    @Test fun parsesUsersFromShellOutput() {
        val users = AppUserControls.parseUsers("""Users:
        UserInfo{0:Owner:13} running
        UserInfo{10:Secure Folder:30}
        garbage line""")
        assertEquals(listOf(RecipeUserInfo(0, "Owner", true), RecipeUserInfo(10, "Secure Folder", false)), users)
    }

    @Test fun parsesPackagesSortedAndDistinct() {
        assertEquals(listOf("com.alpha.app", "com.example.two"), AppUserControls.parsePackages("""package:com.example.two
        package:com.alpha.app
        package:com.example.two

        garbage"""))
    }

    @Test fun parsesUserHandleIds() {
        assertEquals(0, AppUserControls.parseUserHandleId("UserHandle{0}"))
        assertEquals(10, AppUserControls.parseUserHandleId("UserHandle{10}"))
        assertNull(AppUserControls.parseUserHandleId("garbage"))
    }
}
