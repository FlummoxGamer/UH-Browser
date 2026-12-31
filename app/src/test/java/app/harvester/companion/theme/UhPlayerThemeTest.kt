package app.harvester.companion.theme

import org.junit.Assert.assertTrue
import org.junit.Test

class UhPlayerThemeTest {

    @Test
    fun playerMonochromeSchemes_arePureBlackAndWhiteWithoutBlueTint() {
        val schemes = listOf(
            resolvePlayerMonochromeColorScheme(isDark = false, isAmoled = false),
            resolvePlayerMonochromeColorScheme(isDark = true, isAmoled = false),
            resolvePlayerMonochromeColorScheme(isDark = true, isAmoled = true),
        )
        schemes.forEach { scheme ->
            val colors = listOf(
                scheme.primary,
                scheme.onPrimary,
                scheme.primaryContainer,
                scheme.onPrimaryContainer,
                scheme.secondary,
                scheme.secondaryContainer,
                scheme.tertiary,
                scheme.background,
                scheme.onBackground,
                scheme.surface,
                scheme.onSurface,
                scheme.surfaceVariant,
                scheme.onSurfaceVariant,
                scheme.surfaceContainerLowest,
                scheme.surfaceContainerLow,
                scheme.surfaceContainer,
                scheme.surfaceContainerHigh,
                scheme.surfaceContainerHighest,
                scheme.outline,
                scheme.outlineVariant,
            )
            colors.forEach { c ->
                assertTrue(
                    "Expected strictly neutral monochrome color, got $c",
                    UhPlayerMonochromePalette.isNeutralMonochrome(c),
                )
            }
        }
    }
}
