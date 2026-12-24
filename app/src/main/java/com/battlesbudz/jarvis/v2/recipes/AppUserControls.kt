package com.battlesbudz.jarvis.v2.recipes

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.UserHandle
import com.battlesbudz.jarvis.v2.privilege.IPrivilegeHelper
import com.battlesbudz.jarvis.v2.privilege.PrivilegeHandoffState

data class RecipeUserInfo(val id: Int, val name: String, val running: Boolean)

class AppUserControls(
    private val context: Context,
    private val diagnostics: (String) -> Unit = {},
) {
    private fun helper(): IPrivilegeHelper? = runCatching {
        PrivilegeHandoffState.helper.get()?.takeIf { it.isBinderAlive }?.let { IPrivilegeHelper.Stub.asInterface(it) }
    }.getOrNull()

    fun listUsers(): List<RecipeUserInfo> = try {
        val h = helper() ?: return diagnostics("Recipe list_users helper_unavailable").let { emptyList() }
        parseUsers(h.listUsers())
    } catch (failure: Throwable) {
        diagnostics("Recipe list_users failed ${failure.javaClass.simpleName}")
        emptyList()
    }

    fun listPackages(userId: Int): List<String> = try {
        val h = helper() ?: return diagnostics("Recipe list_packages helper_unavailable").let { emptyList() }
        parsePackages(h.listPackages(userId))
    } catch (failure: Throwable) {
        diagnostics("Recipe list_packages failed ${failure.javaClass.simpleName}")
        emptyList()
    }

    fun forceStop(packageName: String, userId: Int): Boolean = try {
        val h = helper() ?: return diagnostics("Recipe force_stop helper_unavailable").let { false }
        h.forceStopPackage(packageName, userId)
    } catch (failure: Throwable) {
        diagnostics("Recipe force_stop failed ${failure.javaClass.simpleName}")
        false
    }

    fun launchInUser(packageName: String, userId: Int, options: Bundle?): Boolean = try {
        val launcherApps = context.getSystemService(LauncherApps::class.java)
            ?: return diagnostics("Recipe launch_in_user failed reason=launcher_unavailable").let { false }
        val profile = launcherApps.profiles.firstOrNull { userIdOf(it) == userId }
            ?: return diagnostics("Recipe launch_in_user failed user=$userId reason=profile_missing").let { false }
        val activity = launcherApps.getActivityList(packageName, profile).firstOrNull()
            ?: return diagnostics("Recipe launch_in_user failed package=$packageName user=$userId reason=activity_missing").let { false }
        launcherApps.startMainActivity(activity.componentName, profile, null, options)
        true
    } catch (failure: Throwable) {
        diagnostics("Recipe launch_in_user failed package=$packageName user=$userId error=${failure.javaClass.simpleName}")
        false
    }

    companion object {
        private val packageNamePattern = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
        private val userPattern = Regex("^UserInfo\\{(\\d+):([^:}]*):[^}]*}(?:\\s+(running))?\\s*$")
        private val handlePattern = Regex("^UserHandle\\{(\\d+)}$")

        fun parseUsers(raw: String): List<RecipeUserInfo> = raw.lineSequence().mapNotNull { line ->
            val match = userPattern.matchEntire(line.trim()) ?: return@mapNotNull null
            val id = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            RecipeUserInfo(id, match.groupValues[2], match.groupValues[3] == "running")
        }.toList()

        fun parsePackages(raw: String): List<String> = raw.lineSequence().mapNotNull { line ->
            val value = line.trim().removePrefix("package:")
            value.takeIf { line.trim().startsWith("package:") && packageNamePattern.matches(it) }
        }.distinct().sorted().toList()

        fun userIdOf(handle: UserHandle): Int? = parseUserHandleId(handle.toString())
        fun parseUserHandleId(text: String): Int? = handlePattern.matchEntire(text)?.groupValues?.get(1)?.toIntOrNull()
    }
}
