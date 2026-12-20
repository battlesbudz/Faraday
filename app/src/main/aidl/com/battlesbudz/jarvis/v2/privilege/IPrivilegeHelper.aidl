package com.battlesbudz.jarvis.v2.privilege;

import android.os.Bundle;
import android.view.Surface;

/** Decision 12 (2026-12-20) approved the app-owned ImageReader surface route. */
interface IPrivilegeHelper {
    int createVirtualDisplay(String name, int width, int height, int densityDpi);
    int createVirtualDisplayWithSurface(String name, int width, int height, int densityDpi, in Surface surface);
    void releaseVirtualDisplay(int displayId);
    boolean enableAccessibilityService(String component);
    boolean grantPermission(String permissionName);
    String getPrivilegeState();
    boolean injectInput(int displayId, in Bundle event);
    boolean moveTaskToDisplay(int taskId, int displayId);
    String getClipboardText();
    boolean setClipboardText(String text);
    /** Returns the newest captured frame of a helper-owned display as a Bundle with keys "width" (int), "height" (int), "rgba" (tightly packed RGBA_8888 byte[]; long edge <= 360 px), and "capturedAtMs" (wall-clock long). Returns null when the display is not helper-owned or no frame is available yet. */
    Bundle readFrame(int displayId);
}
