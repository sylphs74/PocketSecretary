package io.github.sylphs74.pocketsecretary

import io.github.sylphs74.pocketsecretary.theme.vscode.AppPalette
import io.github.sylphs74.pocketsecretary.theme.vscode.Jsonc
import io.github.sylphs74.pocketsecretary.theme.vscode.Plist
import io.github.sylphs74.pocketsecretary.theme.vscode.VsColor
import io.github.sylphs74.pocketsecretary.theme.vscode.VsTheme
import io.github.sylphs74.pocketsecretary.theme.vscode.VsixReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VsCodeThemeTest {
    private fun vsix(files: Map<String, String>): ByteArray = ByteArrayOutputStream().also { bos ->
        ZipOutputStream(bos).use { z -> files.forEach { (k, v) -> z.putNextEntry(ZipEntry(k)); z.write(v.toByteArray()) } }
    }.toByteArray()

    @Test
    fun includeCommentsAndNls() {
        val bytes = vsix(
            mapOf(
                "extension/package.json" to """{ "name": "t", "publisher": "p", "displayName": "%dn%",
                    "contributes": { "themes": [ { "id": "Mine", "label": "%lbl%", "uiTheme": "vs-dark", "path": "./themes/child.json" }, ] } }""",
                "extension/package.nls.json" to """{ "dn": "Test Themes", "lbl": "My Dark" }""",
                "extension/themes/base.json" to """{ // base
                    "colors": { "editor.background": "#101010", "editor.foreground": "#e0e0e0", "button.background": "#2266ff" },
                    "tokenColors": [ { "scope": "string", "settings": { "foreground": "#ce9178" } } ] }""",
                "extension/themes/child.json" to """{ "include": "./base.json", "colors": { "editor.background": "#202020", }, }""",
            )
        )
        val t = VsixReader.readVsix(bytes).single()
        assertEquals("My Dark", t.label)
        assertEquals("Test Themes", t.extension)
        assertEquals("#202020", AppPalette.hex(t.palette.background))
        assertEquals("#2266FF", AppPalette.hex(t.palette.primary))
        assertEquals("#CE9178", AppPalette.hex(t.palette.tertiary))
        assertTrue(t.palette.dark)
        assertTrue(VsColor.contrast(t.palette.onBackground, t.palette.background) >= 4.5)
        assertEquals(t, VsTheme.fromMap(Jsonc.parseObject(Jsonc.stringify(t.toMap()))))
    }

    @Test
    fun colorFormats() {
        assertEquals(0xFFFFFFFFL, VsColor.parse("#fff"))
        assertEquals(0x80112233L, VsColor.parse("#11223380"))
        assertEquals(0xFF808080L, VsColor.over(0x80FFFFFFL, 0xFF000000L))
    }

    private val tmTheme = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>name</key><string>Old &amp; Gold</string>
  <!-- global settings -->
  <key>settings</key>
  <array>
    <dict>
      <key>settings</key>
      <dict>
        <key>background</key><string>#272822</string>
        <key>foreground</key><string><![CDATA[#F8F8F2]]></string>
      </dict>
    </dict>
    <dict>
      <key>name</key><string>String</string>
      <key>scope</key><string>string</string>
      <key>settings</key><dict><key>foreground</key><string>#E6DB74</string></dict>
    </dict>
    <dict>
      <key>scope</key><string>keyword, storage</string>
      <key>settings</key><dict><key>foreground</key><string>#F92672</string><key>fontStyle</key><string/></dict>
    </dict>
  </array>
  <key>semanticClass</key><true/>
  <key>version</key><integer>2</integer>
</dict>
</plist>"""

    @Test
    fun plistParser() {
        val m = Plist.parseObject(tmTheme)
        assertEquals("Old & Gold", m["name"])
        assertEquals(true, m["semanticClass"])
        assertEquals(2.0, m["version"])
        val rules = m["settings"] as List<*>
        assertEquals(3, rules.size)
        assertEquals("#F8F8F2", ((rules[0] as Map<*, *>)["settings"] as Map<*, *>)["foreground"])
        assertEquals("", ((rules[2] as Map<*, *>)["settings"] as Map<*, *>)["fontStyle"])
    }

    @Test
    fun tmThemeAsThemePath() {
        val bytes = vsix(
            mapOf(
                "extension/package.json" to """{ "name": "old", "publisher": "p",
                    "contributes": { "themes": [ { "label": "Old", "uiTheme": "vs-dark", "path": "./Themes/Old.tmTheme" } ] } }""",
                "extension/Themes/Old.tmTheme" to tmTheme,
            )
        )
        val t = VsixReader.readVsix(bytes).single()
        assertEquals("#272822", AppPalette.hex(t.palette.background))
        assertEquals("#E6DB74", AppPalette.hex(t.palette.tertiary))
        assertTrue(t.palette.dark)
    }

    @Test
    fun tokenColorsInSeparateFileAndPathCase() {
        val bytes = vsix(
            mapOf(
                "extension/package.json" to """{ "name": "split", "publisher": "p",
                    "contributes": { "themes": [
                        { "label": "Split Light", "uiTheme": "vs", "path": "./themes/split-light.json" },
                        { "label": "Split Json", "uiTheme": "vs", "path": "./themes/split-json.json" },
                        { "label": "Broken", "uiTheme": "vs", "path": "./themes/missing.json" }
                    ] } }""",
                // package.json と大文字・小文字が違う
                "extension/themes/Split-Light.json" to """{ "colors": { "editor.background": "#fafafa", "editor.foreground": "#333333" },
                    "tokenColors": "./syntax/Old.tmTheme" }""",
                "extension/themes/syntax/Old.tmTheme" to tmTheme,
                "extension/themes/split-json.json" to """{ "colors": { "editor.background": "#ffffff" }, "tokenColors": "./tokens.json" }""",
                "extension/themes/tokens.json" to """[ { "scope": ["string.quoted"], "settings": { "foreground": "#a31515" } } ]""",
            )
        )
        val ts = VsixReader.readVsix(bytes)
        assertEquals(listOf("Split Light", "Split Json"), ts.map { it.label })
        val light = ts[0].palette
        assertFalse(light.dark)
        assertEquals("#FAFAFA", AppPalette.hex(light.background))
        // tmTheme 側の文字列の色（黄色系）を使う。明るい背景に合わせて濃くはなるが色味は残る
        assertTrue(VsColor.r(light.tertiary) > VsColor.b(light.tertiary) && VsColor.g(light.tertiary) > VsColor.b(light.tertiary))
        assertTrue(VsColor.contrast(light.tertiary, light.background) >= 3.0)
        assertEquals("#A31515", AppPalette.hex(ts[1].palette.tertiary))
    }

    @Test
    fun singleTmThemeFile() {
        val t = VsixReader.readThemeFile(tmTheme, "Old.tmTheme")
        assertEquals("Old & Gold", t.label)
        assertEquals("#272822", AppPalette.hex(t.palette.background))
        assertTrue(VsixReader.isThemeSource("a/b/Old.tmTheme"))
        assertFalse(VsixReader.isThemeSource("icon.png"))
    }
}
