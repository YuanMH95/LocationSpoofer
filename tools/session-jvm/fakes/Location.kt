package android.location

class Geocoder(context: android.content.Context, locale: java.util.Locale) {
    companion object { @Volatile var lookup: () -> Unit = {} }
    fun getFromLocation(lat: Double, lng: Double, count: Int): List<Address> {
        lookup()
        return emptyList()
    }
}
class Address {
    val adminArea = ""
    val locality = ""
    val subAdminArea = ""
    val subLocality = ""
    val thoroughfare = ""
    val subThoroughfare = ""
    val countryName = ""
    val featureName = ""
    fun getAddressLine(i: Int) = ""
}
class LocationManager {
    companion object {
        const val GPS_PROVIDER = "gps"
        const val NETWORK_PROVIDER = "network"
        const val FUSED_PROVIDER = "fused"
    }
    fun setTestProviderEnabled(provider: String, enabled: Boolean) = Unit
    fun removeTestProvider(provider: String) = Unit
}
