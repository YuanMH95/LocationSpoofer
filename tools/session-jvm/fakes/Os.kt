package android.os
object Build {
    object VERSION { const val SDK_INT = 31 }
    object VERSION_CODES { const val S = 31 }
}
class ParcelFileDescriptor {
    class AutoCloseOutputStream(fd: ParcelFileDescriptor) : java.io.ByteArrayOutputStream()
}
