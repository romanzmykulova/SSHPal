package cz.netbite.sshpal

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.down
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import cz.netbite.sshpal.term.Agents
import cz.netbite.sshpal.term.Asking
import cz.netbite.sshpal.term.AskingPane
import cz.netbite.sshpal.term.Overview
import cz.netbite.sshpal.term.TmuxPlace
import cz.netbite.sshpal.term.TmuxSession
import cz.netbite.sshpal.term.TmuxWindow
import cz.netbite.sshpal.ui.LocalWaiting
import cz.netbite.sshpal.ui.Tab
import cz.netbite.sshpal.ui.TabState
import cz.netbite.sshpal.ui.WindowTabs
import cz.netbite.sshpal.ui.arranged
import cz.netbite.sshpal.ui.rememberTabRow
import cz.netbite.sshpal.ui.seated
import cz.netbite.sshpal.ui.stateOf
import cz.netbite.sshpal.ui.tabsOf
import cz.netbite.sshpal.ui.theme.SshPalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The order of the tabs, and that it never changes under a finger. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w600dp-h832dp")
class AgentTabsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun w(id: Int, title: String = "", active: Boolean = false, bell: Boolean = false) = TmuxWindow("@$id", id, "", true, title, active, bell, "claude", "/", "host")
    private fun s(id: Int, vararg inside: TmuxWindow) = Tab.Session(TmuxSession("$$id", "s$id", 0, "", 0, inside.size, ""), inside.toList())
    private fun keys(tabs: List<Tab>) = tabs.joinToString(" ") { it.key }

    @Test fun whatNeedsThePersonComesFirst() {
        val tabs = listOf(Tab.Window(w(1, active = true)), Tab.Window(w(2, "⠂ works")), Tab.Window(w(3)), s(2, w(4), w(5, "⠂ works")), Tab.Window(w(6)), Tab.Window(w(7)), s(3, w(8), w(9)))
        assertEquals("nothing known, nothing moves but what works", "@2 $2 @1 @3 @6 @7 $3", keys(arranged(tabs, emptySet(), emptySet())))
        assertEquals("waiting, then finished with the latest first", "@7 $3 @3 @2 $2 @1 @6", keys(arranged(tabs, linkedSetOf("@3", "@9"), setOf("@7"))))
        assertEquals("a session is as urgent as its most urgent window", "$2 @2 @1 @3 @6 @7 $3", keys(arranged(tabs, emptySet(), setOf("@5"))))
        assertEquals("one that asks has not finished", "@3 @2 $2 @1 @6 @7 $3", keys(arranged(tabs, setOf("@3"), setOf("@3"))))
    }

    @Test fun aSessionTellsItsStateAsAWhole() {
        val inside = listOf(w(1), w(2, "⠂ works"), w(3))
        assertEquals(TabState.Working, stateOf(inside, emptySet(), emptySet()))
        assertEquals(TabState.Finished, stateOf(inside, setOf("@3"), emptySet()))
        assertEquals(TabState.Waiting, stateOf(inside, setOf("@3"), setOf("@1")))
        assertEquals(TabState.Rest, stateOf(emptyList(), setOf("@3"), setOf("@1")))
    }

    @Test fun equalIdsOfTwoTmuxesAreTwoTabs() {
        val other = TmuxPlace("/tmp/tmux-1000/other", 1000, null)
        val both = listOf(Tab.Window(w(1)), Tab.Window(w(1).copy(place = other)))
        assertEquals(2, both.map { it.key }.toSet().size)
        val asks = listOf(AskingPane("%1", "@1", true, Asking(null, 1, 0), other))
        assertEquals("the one that asks lives elsewhere", emptySet<String>(), Agents.waiting(listOf(w(1)), asks))
        assertEquals(setOf("@1"), Agents.waiting(listOf(w(1).copy(place = other)), asks))
    }

    @Test fun changingTheSessionLeavesEveryTabOnItsSeat() {
        val one = TmuxSession("$1", "one", 0, "", 0, 2, "") to listOf(w(1, active = true), w(2))
        val two = TmuxSession("$2", "two", 0, "", 0, 2, "") to listOf(w(3, active = true), w(4))
        val three = TmuxSession("$3", "three", 0, "", 0, 1, "") to listOf(w(5))
        val seen = Overview(listOf(one, two, three), emptyList(), 0)
        val opened = setOf("one", "two", "three")
        var held = arranged(tabsOf(one.second, seen, "one", opened), emptySet(), setOf("@5"))
        assertEquals("$3 @1 @2 $2", keys(held))
        // The name of the session is there before its windows.
        for (windows in listOf(one.second, two.second)) held = seated(held, tabsOf(windows, seen, "two", opened))
        val now = tabsOf(two.second, seen, "two", opened).map { it.key }
        assertEquals("$3 $1 @3 @4", held.map { it.key }.filter { it in now }.joinToString(" "))
        assertEquals("a new one pushes nobody aside", "@2 @1 @9", keys(seated(listOf(Tab.Window(w(2)), Tab.Window(w(1))), listOf(Tab.Window(w(9)), Tab.Window(w(1)), Tab.Window(w(2))))))
    }

    private var waiting by mutableStateOf(emptySet<String>())
    private var menu by mutableStateOf(false)
    private var typed = 0
    private val opened = mutableListOf<String>()

    private fun show(sorts: Boolean = true) {
        rule.mainClock.autoAdvance = false
        val tabs = listOf(Tab.Window(w(1, active = true)), Tab.Window(w(2)), Tab.Window(w(3)))
        rule.setContent {
            SshPalTheme(darkTheme = true) {
                CompositionLocalProvider(LocalWaiting provides waiting) {
                    val row = rememberTabRow(tabs, emptySet(), sorts, { menu }) { typed }
                    WindowTabs(row.shown, row, emptySet(), "", null, { opened += it.id }, { opened += "menu of ${it.id}" }, { _, _ -> }, {}, {}, {})
                }
            }
        }
        pass(5_000)
    }

    /** The looper tells Compose about states that changed outside of it. */
    private fun pass(ms: Long) = repeat((ms / 50).toInt()) {
        shadowOf(Looper.getMainLooper()).idle()
        rule.mainClock.advanceTimeBy(50)
    }
    private fun left(window: Int) = rule.onNodeWithTag("window:$window").getUnclippedBoundsInRoot().left
    private fun order() = (1..3).sortedBy { left(it) }
    private fun touch(window: Int, what: TouchInjectionScope.() -> Unit) = rule.onNodeWithTag("window:$window").performTouchInput(what)

    @Test fun theTabUnderTheFingerIsTheOneThatOpens() {
        show()
        touch(2) { down(center) }
        waiting = setOf("@3")
        pass(200)
        assertEquals(listOf(1, 2, 3), order())
        touch(2) { up() }
        pass(100)
        assertEquals(listOf("@2"), opened)
        pass(2_000)
        assertEquals("not yet: a second tap may follow", listOf(1, 2, 3), order())
        pass(5_000)
        assertEquals(listOf(3, 1, 2), order())
    }

    @Test fun aHeldFingerHoldsTheRow() {
        show()
        touch(1) { down(center) }
        waiting = setOf("@3")
        pass(20_000)
        assertEquals(listOf(1, 2, 3), order())
        touch(1) { up() }
        pass(6_000)
        assertEquals(listOf(3, 1, 2), order())
    }

    @Test fun nothingMovesWhileSomebodyTypesOrAMenuIsOpen() {
        show()
        waiting = setOf("@3")
        repeat(10) { typed++; pass(1_000) }
        assertEquals("typing", listOf(1, 2, 3), order())
        menu = true
        pass(20_000)
        assertEquals("a menu", listOf(1, 2, 3), order())
        menu = false
        pass(6_000)
        assertEquals(listOf(3, 1, 2), order())
    }

    /** The finger was on its way to the first tab when another one took its place. */
    @Test fun aTapThatLandsRightAfterTheMoveOpensNothing() {
        show()
        waiting = setOf("@3")
        val since = rule.mainClock.currentTime
        while (order() == listOf(1, 2, 3) && rule.mainClock.currentTime < since + 10_000) pass(50)
        val waited = rule.mainClock.currentTime - since
        assertTrue("it moves after $waited ms", waited in 3_000..4_000)
        // It has arrived, and so does the finger that was meant for the one before it.
        pass(350)
        rule.onNodeWithTag("window:3").performClick()
        pass(100)
        assertEquals(emptyList<String>(), opened)
        pass(2_000)
        assertEquals(listOf(3, 1, 2), order())
        rule.onNodeWithTag("window:3").performClick()
        pass(100)
        assertEquals(listOf("@3"), opened)
    }

    @Test fun switchedOffTheOrderIsThatOfTmux() {
        show(sorts = false)
        waiting = setOf("@3")
        pass(20_000)
        assertEquals(listOf(1, 2, 3), order())
    }
}
