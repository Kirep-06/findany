package com.findany.app.ui.screen

import com.findany.app.data.shizuku.ShizukuStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuDirectoryControlsTest {
    @Test
    fun hidesControlsForEveryStatusWhenIndexingIsDisabled() {
        for (status in ShizukuStatus.entries) {
            assertFalse(status.name, shouldShowShizukuDirectoryControls(enabled = false, status = status))
        }
    }

    @Test
    fun showsControlsOnlyWhenReadyAndIndexingIsEnabled() {
        assertTrue(shouldShowShizukuDirectoryControls(enabled = true, status = ShizukuStatus.Ready))
        for (status in ShizukuStatus.entries - ShizukuStatus.Ready) {
            assertFalse(status.name, shouldShowShizukuDirectoryControls(enabled = true, status = status))
        }
    }
}
