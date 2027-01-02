package com.denser.hyphen.sample.android.eink

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.denser.hyphen.model.MarkupStyle
import com.denser.hyphen.model.MarkupStyleRange
import com.denser.hyphen.sample.files.BenchNotes
import com.denser.hyphen.sample.files.NoteFile
import com.denser.hyphen.sample.shared.monochromeCodeHighlighter
import com.denser.hyphen.state.HyphenTextState
import com.denser.hyphen.state.editsFlow
import com.denser.hyphen.ui.HyphenBasicTextEditor
import com.denser.hyphen.ui.HyphenPaging
import com.denser.hyphen.ui.interaction.LinkInteractions
import com.denser.hyphen.ui.interaction.hyphenInteractions
import com.denser.hyphen.ui.pageDown
import com.denser.hyphen.ui.pageUp
import com.denser.hyphen.ui.style.HyphenStyleConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

/** How long the writing must pause before the note is saved. */
private const val AUTOSAVE_PAUSE_MILLIS = 2_000L

private val Ink = Color.Black
private val Paper = Color.White

private val NoteText = TextStyle(fontSize = 18.sp, lineHeight = 27.sp, color = Ink)
private val BarText = TextStyle(fontSize = 15.sp, color = Ink)
private val BarTextBold = BarText.copy(fontWeight = FontWeight.Bold)

/**
 * The e-ink editor screen.
 *
 * Everything on it is black on white, and nothing moves by itself: no ripple, no
 * overscroll stretch, no dialog window with a dimmed background, no blinking cursor. Each
 * thing the user does changes the screen once.
 *
 * @param onOpened told which note is open, so that the activity can save it when it stops
 * @param onPager given the page-turning function while a note is showing, and null otherwise
 */
@Composable
internal fun EinkEditorScreen(
    folder: File,
    start: StartNote,
    onOpened: (EinkSession?) -> Unit,
    onPager: (((forward: Boolean) -> Unit)?) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(start.name) }
    var session by remember { mutableStateOf<EinkSession?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(name) {
        session = null
        failure = null
        onOpened(null)
        val note = EinkNote(NoteFile(File(folder, name).toPath()))
        when (val opened = note.open()) {
            is EinkNote.Opened.Editable -> session = EinkSession(name, note, opened.state, null, opened.notice)
            is EinkNote.Opened.ReadOnly -> session = EinkSession(name, note, opened.state, opened.reason, null)
            is EinkNote.Opened.Failed -> failure = opened.reason
        }
        onOpened(session)
    }

    // Autosave: each edit starts the wait again, so the note is written once the writing
    // pauses and not at every key. Nothing is serialized until then.
    val current = session
    LaunchedEffect(current) {
        if (current == null || current.readOnly != null) return@LaunchedEffect
        current.state.editsFlow.collectLatest {
            current.edited()
            delay(AUTOSAVE_PAUSE_MILLIS)
            current.save()
        }
    }

    // The scroll position belongs to the note, and is kept while the list of notes is showing.
    val scroll = remember(current) { ScrollState(0) }

    CompositionLocalProvider(LocalOverscrollFactory provides null) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Paper)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            StatusLine(name, current?.status.orEmpty())
            Rule()
            when {
                picking -> NotePicker(
                    folder = folder,
                    onPick = { picked ->
                        scope.launch {
                            // The note being left is saved before another takes its place.
                            current?.save()
                            name = picked
                            picking = false
                        }
                    },
                    onCancel = { picking = false },
                )
                failure != null -> Message(failure.orEmpty())
                current == null -> Message("Opening $name")
                else -> NoteEditor(
                    session = current,
                    scroll = scroll,
                    forTiming = start.forTiming && name == start.name,
                    onPager = onPager,
                    onOpenList = { picking = true },
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.NoteEditor(
    session: EinkSession,
    scroll: ScrollState,
    forTiming: Boolean,
    onPager: (((forward: Boolean) -> Unit)?) -> Unit,
    onOpenList: () -> Unit,
) {
    val state = session.state
    var layout by remember(session) { mutableStateOf<TextLayoutResult?>(null) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    val styles = remember {
        HyphenStyleConfig.eink(Ink) { code = code.copy(highlighter = monochromeCodeHighlighter) }
    }
    val interactions = remember {
        hyphenInteractions {
            // No pop-up menu on a link: a long press opens the plain panel below the note.
            links = LinkInteractions(
                defaultUi = false,
                onLongPress = { link ->
                    link.edit()
                    true
                },
            )
            // A tap on a reference link or on a footnote mark goes where it points.
            passthrough = passthrough.copy(onTap = { it.followReference() || it.jumpToFootnote() })
        }
    }

    val turn: (Boolean) -> Unit = { forward ->
        scope.launch { if (forward) scroll.pageDown(layout) else scroll.pageUp(layout) }
    }
    DisposableEffect(session) {
        onPager(turn)
        onDispose { onPager(null) }
    }

    if (forTiming) {
        LaunchedEffect(session) {
            // The benchmark types with a hardware keyboard: the field needs the focus and a
            // caret far from both ends of the note, and says when it has them.
            withFrameNanos { }
            focus.requestFocus()
            state.moveCaretTo(BenchNotes.typingPlace(state.text))
            repeat(3) { withFrameNanos { } }
            session.ready()
        }
    }

    HyphenBasicTextEditor(
        state = state,
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .focusRequester(focus),
        readOnly = session.readOnly != null,
        textStyle = NoteText,
        styleConfig = styles,
        interactions = interactions,
        // No triggers are configured, and no suggestion list is ever shown.
        showDefaultSuggestionsPopup = false,
        scrollState = scroll,
        cursorBrush = SolidColor(Ink),
        onTextLayout = { layout = it() },
        horizontalPadding = 16.dp,
        cursorBlink = false,
    )

    Rule()
    val link = state.activeLinkForEditing
    if (link != null && session.readOnly == null) {
        LinkPanel(state, link)
    } else {
        val position by remember(session) {
            derivedStateOf { HyphenPaging.position(layout, scroll.value, scroll.viewportSize) }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlainButton("\u2039 Back") { turn(false) }
            PlainButton("Notes", onClick = onOpenList)
            BasicText(
                text = "${position.first} / ${position.second}",
                modifier = Modifier.weight(1f),
                style = BarText.copy(textAlign = TextAlign.Center),
            )
            PlainButton("Next \u203A") { turn(true) }
        }
    }
}

/** The name of the note and what happened to it last. */
@Composable
private fun StatusLine(name: String, status: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BasicText(name, style = BarTextBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicText(
            text = status,
            modifier = Modifier.weight(1f),
            style = BarText.copy(textAlign = TextAlign.End),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The link under a long press, to change, open or remove. It stands in the page itself
 * where the page bar was, so showing it and hiding it each change the screen once.
 */
@Composable
private fun LinkPanel(state: HyphenTextState, link: MarkupStyleRange) {
    val style = link.style as? MarkupStyle.Link ?: return
    val text = remember(link) { TextFieldState(state.textOf(link)) }
    val address = remember(link) { TextFieldState(style.url) }
    val uriHandler = LocalUriHandler.current

    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        PlainField("Text", text)
        Spacer(Modifier.height(6.dp))
        PlainField("Address", address)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PlainButton("Remove link") { state.removeSpan(link) }
            PlainButton("Open") {
                val target = address.text.toString()
                if (target.isNotBlank()) runCatching { uriHandler.openUri(target) }
            }
            Spacer(Modifier.weight(1f))
            PlainButton("Cancel") { state.dismissLinkEdit() }
            PlainButton("Done") {
                val newText = text.text.toString()
                // A link without text would have nothing to show: it is left as it was.
                if (newText.isNotBlank()) state.updateLink(link, newText, address.text.toString())
                state.dismissLinkEdit()
            }
        }
    }
}

/** A one-field form line: a label and a bordered field whose cursor does not blink. */
@Composable
private fun PlainField(label: String, value: TextFieldState) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicText(label, Modifier.width(76.dp), style = BarText)
        BasicTextField(
            state = value,
            modifier = Modifier
                .weight(1f)
                .border(1.dp, Ink)
                .padding(8.dp)
                .onFocusChanged { focused = it.isFocused }
                .drawWithContent {
                    drawContent()
                    // The field's own cursor blinks and cannot be told not to, so it is
                    // hidden and a steady bar is drawn where it would stand.
                    val measured = layout
                    if (focused && measured != null && value.selection.collapsed) {
                        val at = value.selection.start.coerceIn(0, measured.layoutInput.text.length)
                        val place = measured.getCursorRect(at)
                        val width = 2.dp.toPx().roundToInt().coerceAtLeast(1).toFloat()
                        val left = (place.left.roundToInt() - width / 2).coerceIn(0f, (size.width - width).coerceAtLeast(0f))
                        drawRect(Ink, Offset(left, place.top), Size(width, place.height))
                    }
                },
            textStyle = NoteText,
            // A long address wraps, so the field never scrolls sideways under the drawn bar.
            lineLimits = TextFieldLineLimits.MultiLine(1, 4),
            cursorBrush = SolidColor(Color.Unspecified),
            onTextLayout = { layout = it() },
        )
    }
}

/** The `.md` files of the notes folder, to open one. */
@Composable
private fun ColumnScope.NotePicker(folder: File, onPick: (String) -> Unit, onCancel: () -> Unit) {
    val names = remember(folder) {
        folder.list()?.filter(EinkEditorActivity::isNoteName)?.sorted().orEmpty()
    }
    Column(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        BasicText("Notes in ${folder.path}", style = BarText)
        Spacer(Modifier.height(12.dp))
        if (names.isEmpty()) BasicText("There are no .md files in this folder yet.", style = NoteText)
        for (note in names) {
            BasicText(
                text = note,
                style = NoteText,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(interactionSource = null, indication = null, role = Role.Button) { onPick(note) }
                    .padding(vertical = 12.dp),
            )
            Rule()
        }
    }
    Rule()
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        PlainButton("Cancel", onClick = onCancel)
    }
}

@Composable
private fun ColumnScope.Message(text: String) {
    Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        BasicText(text, style = NoteText)
    }
}

/** A button as a bordered word: a press shows nothing, and what it does is the only change. */
@Composable
private fun PlainButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(4.dp)
            .heightIn(min = 44.dp)
            .border(1.dp, Ink)
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = BarTextBold, maxLines = 1)
    }
}

@Composable
private fun Rule() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink))
}
