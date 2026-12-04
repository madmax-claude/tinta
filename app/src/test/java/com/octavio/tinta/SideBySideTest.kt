package com.octavio.tinta

import androidx.window.embedding.SplitAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SideBySideTest {
    @Test
    fun readsTheRatioOfASplit() {
        assertEquals(0.3f, SideBySide.ratioOf(SplitAttributes.SplitType.ratio(0.3f))!!, 1e-6f)
        assertEquals(0.5f, SideBySide.ratioOf(SplitAttributes.SplitType.SPLIT_TYPE_EQUAL)!!, 1e-6f)
        // Una sola mitad o la bisagra no son una proporción que guardar.
        assertNull(SideBySide.ratioOf(SplitAttributes.SplitType.SPLIT_TYPE_EXPAND))
        assertNull(SideBySide.ratioOf(SplitAttributes.SplitType.SPLIT_TYPE_HINGE))
    }
}
