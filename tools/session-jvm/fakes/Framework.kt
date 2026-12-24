package io.github.libxposed.service
class XposedService {
    val remote = android.content.MemoryPrefs()
    fun getRemotePreferences(group: String) = remote
    fun openRemoteFile(name: String) = android.os.ParcelFileDescriptor()
    fun listRemoteFiles() = emptyList<String>()
    fun deleteRemoteFile(name: String) = Unit
}
