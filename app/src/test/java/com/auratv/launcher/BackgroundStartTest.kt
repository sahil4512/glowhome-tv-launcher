package com.auratv.launcher

import com.auratv.launcher.redirect.HomeRedirect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundStartTest {
    @Test fun fireOs5To7CanOpenGlowHomeWithoutOverlayAccess() {
        for (sdk in listOf(22, 25, 28)) assertFalse("API $sdk", HomeRedirect.overlayNeededToOpen(sdk))
    }

    @Test fun fireOs8AndNewerNeedOverlayAccessToOpenGlowHome() {
        for (sdk in listOf(29, 30, 34)) assertTrue("API $sdk", HomeRedirect.overlayNeededToOpen(sdk))
    }
}
