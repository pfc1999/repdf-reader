package com.repdf.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.repdf.app.ui.EInkPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EInkPreferencesTest {
    @Test
    fun eInkPreferenceRoundTripsAndRestoresOriginalValue() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val original = EInkPreferences.isEnabled(context)
        try {
            EInkPreferences.setEnabled(context, true)
            assertTrue(EInkPreferences.isEnabled(context))
            EInkPreferences.setEnabled(context, false)
            assertFalse(EInkPreferences.isEnabled(context))
        } finally {
            EInkPreferences.setEnabled(context, original)
        }
    }
}
