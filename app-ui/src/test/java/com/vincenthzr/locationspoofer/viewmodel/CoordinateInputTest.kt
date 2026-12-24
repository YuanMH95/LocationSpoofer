package com.vincenthzr.locationspoofer.viewmodel

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CoordinateInputTest {
    @Test fun generatedCoordinatesRemainParseableAcrossLocales() {
        val original = Locale.getDefault(Locale.Category.FORMAT)
        try {
            for (locale in listOf(Locale.US, Locale.GERMANY, Locale.forLanguageTag("ar-EG"))) {
                Locale.setDefault(Locale.Category.FORMAT, locale)
                assertEquals("31.230400", formatCoordinateInput(31.2304))
                assertEquals("-0.000012", formatCoordinateInput(-0.000012))
                assertEquals(121.123457, formatCoordinateInput(121.1234568).toDoubleOrNull())
            }
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, original)
        }
    }
}
