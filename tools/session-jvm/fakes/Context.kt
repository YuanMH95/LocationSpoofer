package android.content

class Context {
    companion object { const val MODE_PRIVATE = 0; const val LOCATION_SERVICE = "location" }
    private val stores = mutableMapOf<String, MemoryPrefs>()
    fun getSharedPreferences(name: String, mode: Int) = stores.getOrPut(name) { MemoryPrefs() }
    fun getSystemService(name: String): Any? = null
}

class MemoryPrefs {
    private val values = java.util.concurrent.ConcurrentHashMap<String, Any>()
    val all get() = values.toMap()
    fun getString(k: String, fallback: String?) = values[k] as? String ?: fallback
    fun getBoolean(k: String, fallback: Boolean) = values[k] as? Boolean ?: fallback
    fun edit() = this
    fun putString(k: String, v: String) = apply { values[k] = v }
    fun putBoolean(k: String, v: Boolean) = apply { values[k] = v }
    fun remove(k: String) = apply { values.remove(k) }
    fun commit() = true
    fun apply() = Unit
}
