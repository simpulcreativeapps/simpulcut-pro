package io.github.artcraftandroid.capcraft.ui.common.kit

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class SheetSizeTest {
    @Test
    fun shortPanelsAreCompactAndTheRestMedium() {
        assertEquals(SheetSize.Compact, sizeFor(150.dp))
        assertEquals(SheetSize.Compact, sizeFor(250.dp))
        assertEquals(SheetSize.Medium, sizeFor(251.dp))
        assertEquals(SheetSize.Medium, sizeFor(380.dp))
    }

    @Test
    fun mediumIsFortyPercentKeptBetween300And360() {
        assertEquals(240.dp, sheetHeight(SheetSize.Compact, 900.dp, 500.dp))
        assertEquals(300.dp, sheetHeight(SheetSize.Medium, 640.dp, 500.dp)) // 256 → 300
        assertEquals(320.dp, sheetHeight(SheetSize.Medium, 800.dp, 500.dp))
        assertEquals(360.dp, sheetHeight(SheetSize.Medium, 915.dp, 500.dp)) // 366 → 360
        assertEquals(500.dp, sheetHeight(SheetSize.Tall, 915.dp, 500.dp))
    }

    @Test
    fun theMediumSheetLeavesAtLeastHalfOfASmallScreenToThePreview() {
        val screen = 640.dp
        val sheet = sheetHeight(SheetSize.Medium, screen, 500.dp)
        assert(sheet <= screen * 0.55f)
    }
}
