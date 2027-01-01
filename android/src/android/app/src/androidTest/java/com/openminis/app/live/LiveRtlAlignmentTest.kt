package com.openminis.app.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test

class LiveRtlAlignmentTest {
    @get:Rule val compose = createComposeRule()
    @Test fun topStartIsPhysicalRightInRtl() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Box(Modifier.size(200.dp).testTag("root")) {
                    Box(Modifier.align(Alignment.TopStart).size(40.dp).testTag("live"))
                }
            }
        }
        compose.onNodeWithTag("live").assertLeftPositionInRootIsEqualTo(160.dp)
    }
}
