package com.vincenthzr.locationspoofer.viewmodel

import java.util.Locale

/** Generated input must round-trip through toDoubleOrNull regardless of device locale. */
internal fun formatCoordinateInput(value: Double): String = String.format(Locale.US, "%.6f", value)
