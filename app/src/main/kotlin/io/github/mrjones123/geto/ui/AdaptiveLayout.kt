package io.github.mrjones123.geto.ui

/** Material 3 window width classes: Compact (<600dp), Medium (600-839dp), Expanded (>=840dp). */
enum class LayoutClass { COMPACT, MEDIUM, EXPANDED }

/** Derived layout parameters for phones, foldables, and tablets (portrait & landscape). */
data class ScreenLayout(
    val layoutClass: LayoutClass,
    val permanentDrawer: Boolean,
    val twoPaneHome: Boolean,
    val contentMaxWidthDp: Int,
    val dialogFullScreen: Boolean,
)

fun computeScreenLayout(widthDp: Int, heightDp: Int): ScreenLayout {
    val cls = when {
        widthDp >= 840 -> LayoutClass.EXPANDED
        widthDp >= 600 -> LayoutClass.MEDIUM
        else -> LayoutClass.COMPACT
    }
    return ScreenLayout(
        layoutClass = cls,
        permanentDrawer = cls == LayoutClass.EXPANDED,
        twoPaneHome = widthDp >= 720 && heightDp < 840,
        contentMaxWidthDp = when (cls) {
            LayoutClass.COMPACT -> widthDp.coerceAtLeast(320)
            LayoutClass.MEDIUM -> 720
            LayoutClass.EXPANDED -> 820
        },
        dialogFullScreen = cls == LayoutClass.COMPACT,
    )
}
