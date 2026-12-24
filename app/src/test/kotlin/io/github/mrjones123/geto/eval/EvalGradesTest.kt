package io.github.mrjones123.geto.eval

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EvalGradesTest {
    @Test
    fun heading() {
        assertThat(htmlHasHeading("<h1>Hello</h1>", "Hello")).isTrue()
        assertThat(htmlHasHeading("<h1 class=\"hero\">Hello <em>there</em></h1>", "hello")).isTrue()
        assertThat(htmlHasHeading("<h2>Hello</h2>", "Hello")).isFalse()
        assertThat(htmlHasHeading("<h1>Hi</h1>", "Hello")).isFalse()
        assertThat(htmlHasHeading("<h1>Hello</h1>", "Hell")).isTrue()
    }

    @Test
    fun classToken() {
        assertThat(htmlHasClass("<p class=\"hero\">x</p>", "hero")).isTrue()
        assertThat(htmlHasClass("<p class='intro hero big'>x</p>", "hero")).isTrue()
        assertThat(htmlHasClass("<p class=\"heron\">x</p>", "hero")).isFalse()
        assertThat(htmlHasClass("<div><span class=\"Hero\">x</span></div>", "hero")).isTrue()
    }

    @Test
    fun bodyColors() {
        assertThat(cssBodyDarkWithLightText("body { background: #111; color: #fff; }")).isTrue()
        assertThat(cssBodyDarkWithLightText("body {\n  background-color: #1e1e1e;\n  color: white;\n}")).isTrue()
        assertThat(cssBodyDarkWithLightText("body { background: rgb(17, 17, 17); color: rgb(255, 255, 255); }")).isTrue()
        assertThat(cssBodyDarkWithLightText("body { background: #fff; color: #111; }")).isFalse()
        assertThat(cssBodyDarkWithLightText("body { background: lightgray; color: #333; }")).isFalse()
        assertThat(cssBodyDarkWithLightText("body { color: white; }")).isFalse()
        assertThat(cssBodyDarkWithLightText("body {\n  background-color: #0a0a0a; /* dark */\n  color: #ffffff; /* white */\n}")).isTrue()
        assertThat(cssBodyDarkWithLightText("body { background: black; } header { color: white; }")).isFalse()
        assertThat(cssBodyDarkWithLightText("html { background: black; color: white; }")).isFalse()
    }

    @Test
    fun consoleLog() {
        assertThat(jsLogs("console.log(\"ready\");", "ready")).isTrue()
        assertThat(jsLogs("console.log('App Ready');", "ready")).isTrue()
        assertThat(jsLogs("console.log(`now ready`);", "ready")).isTrue()
        assertThat(jsLogs("const ready = 1;", "ready")).isFalse()
        assertThat(jsLogs("console.log(\"hello\");", "ready")).isFalse()
    }
}
