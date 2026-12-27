package cafe.miafetta.tsuki.ui.state

import java.text.Normalizer

internal data class UiAccount(val id: String, val name: String, val roles: List<UiRole>)

// Compare display names only. Other format characters can change emoji or script shaping.
internal fun String.accountNameKey(): String =
    Normalizer.normalize(filterNot { it == '\u200B' || it == '\u2060' }.trim(), Normalizer.Form.NFC)
