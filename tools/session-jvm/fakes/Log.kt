package android.util
object Log {
    fun w(tag: String, message: String, error: Throwable? = null) = Unit
    fun e(tag: String, message: String, error: Throwable? = null) = Unit
}
