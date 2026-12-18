package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Whether the signed-in area is laid out for a wide window ([TWO_PANE_MIN_WIDTH] or more): the vault page in two panes. */
internal val LocalWideWindow = compositionLocalOf { false }

/** The tags of the wide window's two panes and of a page's centred column, by which the layout can be read. */
internal const val LIST_PANE_TAG = "vault-list-pane"
internal const val ITEM_PANE_TAG = "vault-item-pane"
internal const val PAGE_COLUMN_TAG = "signed-in-page"

/** The list's own lazy items above its rows ([VaultItemsList]): the attention area, the search, the lines under it. */
internal const val LIST_ROWS_START = 3

/**
 * The signed-in area's frame. Below [TWO_PANE_MIN_WIDTH]: one column of at most [SIGNED_IN_MAX_WIDTH], top-centred, as
 * before. Wider, the [vault] page takes a centred frame of at most [WIDE_FRAME_MAX_WIDTH] with [WIDE_FRAME_MARGIN] at
 * each side (its toolbar at the top, the two panes under it), and a page of its own one centred column of at most
 * [WIDE_PAGE_MAX_WIDTH]: long lines and cards stretched across a wide window are hard to read.
 */
@Composable
internal fun SignedInFrame(vault: Boolean, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= TWO_PANE_MIN_WIDTH
        val frame = when {
            !wide -> Modifier.widthIn(max = SIGNED_IN_MAX_WIDTH)
            vault -> Modifier.padding(horizontal = WIDE_FRAME_MARGIN).widthIn(max = WIDE_FRAME_MAX_WIDTH)
            else -> Modifier.widthIn(max = WIDE_PAGE_MAX_WIDTH).testTag(PAGE_COLUMN_TAG)
        }
        CompositionLocalProvider(LocalWideWindow provides wide) {
            Column(frame.fillMaxSize(), content = content)
        }
    }
}

/**
 * A view that takes the whole vault page (vault health, the trash, Import, Export): in a wide window one centred column
 * of at most [WIDE_PAGE_MAX_WIDTH] under the toolbar; otherwise drawn as it is.
 */
@Composable
internal fun PageFrame(wide: Boolean, content: @Composable () -> Unit) {
    if (!wide) return content()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = WIDE_PAGE_MAX_WIDTH).fillMaxSize().testTag(PAGE_COLUMN_TAG)) { content() }
    }
}

/**
 * The wide window's vault page: the [list] pane, [LIST_PANE_WIDTH] wide, a line in the outline colour, and the [item]
 * pane with the rest; each scrolls on its own. Outside the editor, Down and Up move the selection along [rows] (Down with
 * nothing selected takes the first row) and keep the selected row in view, and Enter on the frame itself opens the
 * selected item's editor; Esc in the editor does what its Cancel does. The frame never takes the focus by itself: a
 * screen reader's focus is moved only by the person. It is a stop that Tab reaches, and the keys also come up to it from
 * a row with the focus; a field with the focus keeps the keys it uses.
 */
@Composable
internal fun TwoPaneFrame(
    rows: List<String>, selected: String?, editing: Boolean, listState: LazyListState,
    onSelect: (String) -> Unit, onEnter: () -> Unit, onEscape: () -> Unit,
    list: @Composable () -> Unit, item: @Composable () -> Unit,
) {
    var itself by remember { mutableStateOf(false) }
    fun move(by: Int): Boolean {
        if (rows.isEmpty()) return false
        val at = rows.indexOf(selected)
        val next = if (at < 0) 0 else (at + by).coerceIn(0, rows.lastIndex)
        onSelect(rows[next])
        listState.keepInView(LIST_ROWS_START + next)
        return true
    }
    Row(
        Modifier.fillMaxSize()
            // Esc reaches the editor's leave question before a field in the editor can take the key.
            .onPreviewKeyEvent { ev -> ev.type == KeyEventType.KeyDown && ev.key == Key.Escape && editing.also { if (it) onEscape() } }
            // The other keys come up from what has the focus, after it has used what it needs. Enter opens the editor only
            // from the frame itself: a row takes Enter as its own click, and an Enter a field leaves is not one for the item.
            .onKeyEvent { ev ->
                when {
                    ev.type != KeyEventType.KeyDown || editing -> false
                    ev.key == Key.DirectionDown -> move(1)
                    ev.key == Key.DirectionUp -> move(-1)
                    ev.key == Key.Enter || ev.key == Key.NumPadEnter -> (itself && selected != null).also { if (it) onEnter() }
                    else -> false
                }
            }
            .onFocusChanged { itself = it.isFocused }
            .focusTarget(),
    ) {
        Box(Modifier.width(LIST_PANE_WIDTH).fillMaxHeight().testTag(LIST_PANE_TAG)) { list() }
        Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
        Box(Modifier.weight(1f).fillMaxHeight().testTag(ITEM_PANE_TAG)) { item() }
    }
}

/**
 * What is open in the item pane (the item's page, its editor or its earlier versions). It reads as it does in the single
 * column: at most that column's width, from the pane's left edge, so on a wide window a button or a Copy stays near its
 * value. The pane's empty mark is not held to that width; it centres in the whole pane.
 */
@Composable
internal fun ItemPaneContent(content: @Composable () -> Unit) {
    Box(Modifier.widthIn(max = SIGNED_IN_MAX_WIDTH).fillMaxHeight()) { content() }
}

/**
 * Scrolls the list so the lazy item at [index] is in view, below the search box that is held at the list's top and
 * covers what scrolls under it; an item already in view stays where it is.
 */
private fun LazyListState.keepInView(index: Int) {
    val info = layoutInfo
    val row = info.visibleItemsInfo.firstOrNull { it.index == index }
    val top = info.visibleItemsInfo.firstOrNull { it.key == "search" }?.let { it.offset + it.size } ?: info.viewportStartOffset
    val bottom = info.viewportEndOffset - info.afterContentPadding
    when {
        row == null || row.offset < top -> requestScrollToItem(index, -top.coerceAtLeast(0))
        row.offset + row.size > bottom -> requestScrollToItem(firstVisibleItemIndex, firstVisibleItemScrollOffset + (row.offset + row.size - bottom))
    }
}

/** The item pane with nothing selected while the list shows a row: the empty mark, gold, over the line asking for one. */
@Composable
internal fun ItemPaneEmpty() {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        EmptyDiamond(44.dp)
        Spacer(Modifier.height(12.dp))
        Say(UiText.ph(Placeholder.ITEM_PANE_EMPTY), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The empty-state mark: the Ingwaz rune reduced to its enclosing diamond, drawn as an outline. Purely decorative. */
@Composable
private fun EmptyDiamond(size: Dp, color: Color = MaterialTheme.colorScheme.primary) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension / 24f
        val diamond = Path().apply {
            moveTo(12f * u, 4.5f * u); lineTo(19f * u, 12f * u); lineTo(12f * u, 19.5f * u); lineTo(5f * u, 12f * u); close()
        }
        drawPath(diamond, color, style = Stroke(width = 1.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * Whether the list row drawn under it is the selected one: true or false in the wide window's list, where a row can be
 * selected, and null elsewhere, where the row is drawn as before.
 */
internal val LocalRowSelected = compositionLocalOf<Boolean?> { null }

/** Draws [row] as a list row that [isSelected] says is selected or not (null where rows cannot be selected). */
@Composable
internal fun SelectableRow(isSelected: Boolean?, row: @Composable () -> Unit) =
    CompositionLocalProvider(LocalRowSelected provides isSelected, content = row)

/**
 * A list row where a row can be selected (the wide window's list; [isSelected] null elsewhere, where the row is drawn as
 * before): the selected one reports itself selected to screen readers, and is drawn with a gold edge on the cards' own
 * fill ([selectedRowBorder]).
 */
internal fun Modifier.selectedRow(isSelected: Boolean?): Modifier = if (isSelected == null) this else semantics { selected = isSelected }

@Composable
internal fun selectedRowBorder(isSelected: Boolean?): BorderStroke? =
    if (isSelected == true) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null
