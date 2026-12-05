package io.github.mouse233.bluehotspot.server.tethering

/** Android's AppOps package names for the two identities Shizuku can run as. */
internal enum class ShizukuTetheringIdentity(val uid: Int, val packageName: String) {
    ROOT(0, "root"),
    SHELL(2000, "com.android.shell");

    companion object {
        fun fromUid(uid: Int): ShizukuTetheringIdentity? = entries.firstOrNull { it.uid == uid }
    }
}
