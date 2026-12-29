package io.github.mrjones123.geto.ui

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AdaptiveLayoutTest {
    @Test
    fun `phone portrait uses compact modal drawer and full screen dialog`() {
        val layout = computeScreenLayout(widthDp = 412, heightDp = 915)
        assertThat(layout.layoutClass).isEqualTo(LayoutClass.COMPACT)
        assertThat(layout.permanentDrawer).isFalse()
        assertThat(layout.twoPaneHome).isFalse()
        assertThat(layout.dialogFullScreen).isTrue()
    }

    @Test
    fun `tablet portrait uses medium layout with bounded dialog`() {
        val layout = computeScreenLayout(widthDp = 800, heightDp = 1280)
        assertThat(layout.layoutClass).isEqualTo(LayoutClass.MEDIUM)
        assertThat(layout.permanentDrawer).isFalse()
        assertThat(layout.twoPaneHome).isFalse()
        assertThat(layout.contentMaxWidthDp).isEqualTo(720)
        assertThat(layout.dialogFullScreen).isFalse()
    }

    @Test
    fun `tablet landscape uses expanded permanent drawer and two pane home`() {
        val layout = computeScreenLayout(widthDp = 1280, heightDp = 800)
        assertThat(layout.layoutClass).isEqualTo(LayoutClass.EXPANDED)
        assertThat(layout.permanentDrawer).isTrue()
        assertThat(layout.twoPaneHome).isTrue()
        assertThat(layout.contentMaxWidthDp).isEqualTo(820)
        assertThat(layout.dialogFullScreen).isFalse()
    }
}
