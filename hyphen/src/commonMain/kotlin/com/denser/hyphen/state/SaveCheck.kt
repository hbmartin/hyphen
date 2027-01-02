package com.denser.hyphen.state

import com.denser.hyphen.model.MarkupStyleRange

/**
 * What [HyphenTextState.checkSave] found when it read the Markdown about to be saved the
 * way a fresh editor would.
 */
sealed interface SaveCheck {

    /** Reopening the saved Markdown gives exactly the text and styles on screen. */
    data object Matches : SaveCheck

    /**
     * Reopening the saved Markdown gives different text.
     *
     * @property offset The first position at which the two texts differ.
     * @property inEditor The editor's text around [offset].
     * @property whenReopened The reopened text around [offset].
     */
    data class TextDiffers(
        val offset: Int,
        val inEditor: String,
        val whenReopened: String,
    ) : SaveCheck

    /**
     * Reopening the saved Markdown gives the same text with different styles: a link, a
     * heading or some emphasis would come back changed.
     *
     * @property onlyInEditor Styles on screen that the reopened text lacks.
     * @property onlyWhenReopened Styles the reopened text has that are not on screen.
     */
    data class StylesDiffer(
        val onlyInEditor: List<MarkupStyleRange>,
        val onlyWhenReopened: List<MarkupStyleRange>,
    ) : SaveCheck

    /** The saved Markdown could not be read back at all. */
    data class Unreadable(val cause: Throwable) : SaveCheck
}
