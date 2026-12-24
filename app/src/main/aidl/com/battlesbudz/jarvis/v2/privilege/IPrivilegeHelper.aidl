package com.battlesbudz.jarvis.v2.privilege;

import android.os.Bundle;
import android.view.Surface;

/** Closed helper contract including the approved shell channel; paired-UID gate unchanged. */
interface IPrivilegeHelper {
    int createVirtualDisplay(String name, int width, int height, int densityDpi);
    int createVirtualDisplayWithFlags(String name, int width, int height, int densityDpi, int flagsVariant);
/** Decision 12 (2026-12-20) approved the app-owned ImageReader surface route. */
    int createVirtualDisplayWithSurface(String name, int width, int height, int densityDpi, in Surface surface);
    void releaseVirtualDisplay(int displayId);
    String launchOnDisplay(String component, int displayId);
    int findTaskId(String packageName);
    boolean enableAccessibilityService(String component);
    boolean grantPermission(String permissionName);
    String getPrivilegeState();
    boolean injectInput(int displayId, in Bundle event);
    boolean moveTaskToDisplay(int taskId, int displayId);
    /** Decision 10: move a package task from an owned display to main or another owned display. */
    boolean movePackageTaskToDisplay(String packageName, int fromDisplayId, int toDisplayId);
    String getClipboardText();
    boolean setClipboardText(String text);
    /** Returns the newest captured frame of a helper-owned display as a Bundle with keys "width" (int), "height" (int), "rgba" (tightly packed RGBA_8888 byte[]; long edge <= 360 px), and "capturedAtMs" (wall-clock long). Returns null when the display is not helper-owned or no frame is available yet. */
    Bundle readFrame(int displayId);
    String runAppFunctionCommand(String operation, String packageName, String functionId, String parametersJson);
    // Rebinds an enabled accessibility service that is no longer connected.
    boolean restartAccessibilityService(String component);
    // Grants the app the secure-settings permission needed for boot restore.
    boolean prepareBootRestore();
    // Controls whether this resident helper may bring Faraday back after death.
    boolean setAppRestoreWish(boolean enabled);
    /** Stops a package for the requested Android user. */
    boolean forceStopPackage(String packageName, int userId);
    /** Returns raw pm list users output, or an empty string on failure. */
    String listUsers();
    /** Returns raw pm list packages output for a user, or an empty string on failure. */
    String listPackages(int userId);
    String runShellCommand(String command, int timeoutMs);
}
