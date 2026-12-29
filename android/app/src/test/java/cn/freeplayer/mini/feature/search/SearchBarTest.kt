package cn.freeplayer.mini.feature.search

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import cn.freeplayer.mini.R
import cn.freeplayer.mini.TvMode
import cn.freeplayer.mini.core.ui.Tokens
import cn.freeplayer.mini.core.ui.widget.FpChip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h640dp-mdpi")
class SearchBarTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun allFilterChangesColorInBothThemesAndResetsWhenTheSourceChanges() {
        val preferences = context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
        val original = preferences.getString("theme_mode", null)
        try {
            for (mode in listOf("dark", "light")) {
                preferences.edit().putString("theme_mode", mode).apply()
                val palette = Tokens.palette(context)
                var changes = 0
                val filters = SearchFilters(context, View.generateViewId(), { false }) { changes++ }
                filters.reset(true)
                val chips = filters.descendants.filterIsInstance<FpChip>().toList()
                val all = chips.single { it.text == context.getString(R.string.search_filter_all) }
                val film = chips.single { it.text == context.getString(R.string.search_filter_film) }
                assertTrue(all.isSelected)
                assertEquals(palette.accent, all.currentTextColor)
                assertEquals(palette.textDim, film.currentTextColor)
                film.performClick()
                film.performClick()
                assertEquals(1, changes)
                assertEquals("film", filters.value)
                assertFalse(all.isSelected)
                assertEquals(palette.textDim, all.currentTextColor)
                assertEquals(palette.accent, film.currentTextColor)
                all.performClick()
                assertEquals("", filters.value)
                assertEquals(palette.accent, all.currentTextColor)
                film.performClick()
                filters.reset(false)
                assertEquals(View.GONE, filters.visibility)
                assertEquals("", filters.value)
                filters.reset(true)
                assertTrue(all.isSelected && !film.isSelected)
                assertEquals(3, changes)
            }
        } finally {
            preferences.edit().putString("theme_mode", original).apply()
        }
    }

    @Test fun compactRowFitsClearAndSubmitWithoutReplacingTheEditor() {
        val queries = mutableListOf<String>()
        val changes = mutableListOf<String>()
        val bar = SearchBar(context, {}, { changes.add(it) }, { queries.add(it) }, { false })
        val editor = bar.descendants.filterIsInstance<EditText>().single()
        val clear = bar.descendants.single { it.contentDescription == context.getString(R.string.search_clear_input) }
        val action = bar.descendants.filterIsInstance<Button>().single()
        assertEquals(View.GONE, clear.visibility)
        assertFalse(action.isEnabled)
        assertEquals(context.getString(R.string.search_hint), editor.hint)
        assertEquals(null, editor.ellipsize)
        editor.setText("  长片名".repeat(12))
        bar.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        bar.layout(0, 0, 320, bar.measuredHeight)
        val field = editor.parent as View
        val row = field.parent as View
        assertTrue(editor.width >= 96 && editor.right <= clear.left)
        assertTrue(clear.width >= 48 && field.right <= action.left && action.right <= row.width)
        editor.onEditorAction(EditorInfo.IME_ACTION_SEARCH)
        assertEquals(listOf(bar.query), queries)
        bar.setQuery("Another title")
        assertEquals(1, changes.size)
        assertTrue(action.performClick())
        assertEquals("Another title", queries.last())
        assertTrue(clear.performClick())
        assertEquals("", changes.last())
        assertEquals(View.VISIBLE, action.visibility)
        assertFalse(action.isEnabled)
        assertTrue(editor.isFocused)
        assertSame(editor, bar.descendants.filterIsInstance<EditText>().single())
        val hint = editor.hint.toString()
        assertTrue(hint == context.getString(R.string.search_hint) || hint == context.getString(R.string.search_hint_short))
        assertFalse(hint.contains("…") || hint.contains("..."))
        val available = editor.width - editor.compoundPaddingLeft - editor.compoundPaddingRight
        assertTrue(available <= 0 || editor.paint.measureText(hint) <= available + 1f)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-notouch", shadows = [TvMode::class])
    fun remoteOkEditsEnterSubmitsAndDownMovesFocus() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val target = Button(activity)
        val queries = mutableListOf<String>()
        val bar = SearchBar(activity, {}, {}, { queries.add(it) }, { target.requestFocus() })
        try {
            activity.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(bar)
                addView(target)
            })
            val editor = bar.descendants.filterIsInstance<EditText>().single()
            bar.setQuery("  search term  ")
            bar.edit(showKeyboard = false)
            assertTrue(editor.isFocused)
            assertTrue(editor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
            assertTrue(queries.isEmpty())
            assertTrue(editor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            assertTrue(editor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)))
            assertEquals(listOf("search term"), queries)
            assertTrue(editor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
            assertTrue(target.isFocused)
            bar.edit(showKeyboard = false, selectAll = true)
            assertEquals(0, editor.selectionStart)
            assertEquals(editor.length(), editor.selectionEnd)
            bar.setAvailable(false)
            assertFalse(editor.isShown)
            assertTrue(bar.focusParked)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun modernNativeEditorUsesRuntimeAccent() {
        val editor = SearchBar(context, {}, {}, {}, { false }).descendants.filterIsInstance<EditText>().single()
        val accent = Tokens.palette(context).accent
        assertEquals(accent, editor.linkTextColors.defaultColor)
        assertEquals(accent and 0xFFFFFF, editor.highlightColor and 0xFFFFFF)
        assertEquals(accent, (editor.textCursorDrawable as GradientDrawable).color!!.defaultColor)
    }

    @Test
    @Config(sdk = [28])
    fun legacyNativeEditorGetsSearchCursorAndHandlesFromLightStyle() {
        val prefs = context.getSharedPreferences("fp_settings", Context.MODE_PRIVATE)
        prefs.edit().putString("theme_mode", "light").commit()
        try {
            val editor = SearchBar(context, {}, {}, {}, { false }).descendants.filterIsInstance<EditText>().single()
            val accent = TypedValue()
            assertTrue(editor.context.theme.resolveAttribute(android.R.attr.colorAccent, accent, true))
            assertEquals(Tokens.light.accent, accent.data)
            val attrs = intArrayOf(android.R.attr.textCursorDrawable, android.R.attr.textSelectHandle,
                android.R.attr.textSelectHandleLeft, android.R.attr.textSelectHandleRight)
            val style = editor.context.obtainStyledAttributes(null, attrs, android.R.attr.editTextStyle, 0)
            try {
                assertEquals(R.drawable.search_caret, style.getResourceId(0, 0))
                assertEquals(R.drawable.search_handle_insert, style.getResourceId(1, 0))
                assertEquals(R.drawable.search_handle_left, style.getResourceId(2, 0))
                assertEquals(R.drawable.search_handle_right, style.getResourceId(3, 0))
            } finally {
                style.recycle()
            }
        } finally {
            prefs.edit().remove("theme_mode").commit()
        }
    }
}
