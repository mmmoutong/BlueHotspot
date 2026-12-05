package io.github.mouse233.bluehotspot.server.tethering;

import io.github.mouse233.bluehotspot.server.tethering.ITetheringResultCallback;

interface IShizukuTetheringService {
    int getUid() = 1;
    String getOpPackageName() = 2;
    boolean hasTetheringPermission() = 3;
    oneway void start(ITetheringResultCallback callback) = 4;
    oneway void stop(ITetheringResultCallback callback) = 5;
    oneway void check(ITetheringResultCallback callback) = 6;

    // Reserved by Shizuku for removing a UserService after an app update.
    void destroy() = 16777114;
}
