package com.habitbeads.app

import org.junit.Assert.assertEquals
import org.junit.Test

class InstalledBuildLabelTest {
    @Test fun showsInstalledNameAndFullCode() {
        assertEquals("v0.1.0-portrait.1047 · Build 1047", installedBuildLabel("0.1.0-portrait.1047", 1047L))
        assertEquals("v2 · Build 4294967297", installedBuildLabel("2", 4294967297L))
    }

    @Test fun keepsBuildWhenNameIsMissing() {
        assertEquals("Build 48", installedBuildLabel(null, 48L))
        assertEquals("Build 48", installedBuildLabel(" ", 48L))
    }
}
