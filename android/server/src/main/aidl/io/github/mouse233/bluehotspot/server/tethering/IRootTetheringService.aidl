package io.github.mouse233.bluehotspot.server.tethering;

import io.github.mouse233.bluehotspot.server.tethering.ITetheringResultCallback;

oneway interface IRootTetheringService {
    void check(ITetheringResultCallback callback);
    void start(ITetheringResultCallback callback);
    void stop(ITetheringResultCallback callback);
    void shutdown();
}
