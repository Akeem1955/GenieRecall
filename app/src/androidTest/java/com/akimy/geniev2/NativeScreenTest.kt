package com.akimy.geniev2

import android.app.UiAutomation
import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/** Reads real platform nodes from a window. Leaves enabled accessibility services running. */
@RunWith(AndroidJUnit4::class)
class NativeScreenTest {
    @Test fun clicksAndWritesThroughNativeNodesWhileProtectingExistingTextAndPasswords() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val clicks = AtomicInteger()
        lateinit var form: LinearLayout
        lateinit var button: Button
        lateinit var message: EditText
        try {
            instrumentation.runOnMainSync {
                form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                form.addView(TextView(activity).apply { text = "Inbox"; isAccessibilityHeading = true })
                message = EditText(activity).apply { hint = "Message" }
                form.addView(message)
                repeat(5) { index -> form.addView(Button(activity).apply { text = "Folder ${index + 1}" }) }
                button = Button(activity).apply { text = "Open search"; setOnClickListener { clicks.incrementAndGet() } }
                form.addView(button)
                activity.setContentView(form)
            }

            fun scan(label: String, choice: Selection? = null): ScanResult? {
                val deadline = SystemClock.uptimeMillis() + 5000
                while (SystemClock.uptimeMillis() < deadline) {
                    val root = automation.rootInActiveWindow
                    if (root != null) {
                        try {
                            if (root.packageName == context.packageName &&
                                root.findAccessibilityNodeInfosByText(label).isNotEmpty()) {
                                return inspectTree(root, "Fixture", choice)
                            }
                        } finally {
                            @Suppress("DEPRECATION")
                            root.recycle()
                        }
                    }
                    SystemClock.sleep(60)
                }
                throw AssertionError("The test activity did not expose the expected native view")
            }

            val initial = requireNotNull(scan("Open search")).reading
            assertEquals("Inbox", initial.screen.title)
            assertTrue(initial.choices().size > 4)
            val pick = Selection(initial, requireNotNull(initial.spokenChoice("Open search")), fromScreenshot = true)
            assertTrue(requireNotNull(scan("Open search", pick)).activated)
            instrumentation.waitForIdleSync()
            assertEquals(1, clicks.get())
            instrumentation.runOnMainSync { button.text = "Send" }
            assertFalse(requireNotNull(scan("Send", pick)).activated)
            assertEquals(1, clicks.get())

            val conversation = requireNotNull(scan("Send")).reading
            val field = conversation.choices().single { it.editable }
            assertEquals("Message", field.label)
            assertTrue(requireNotNull(scan("Send", Selection(conversation, field))).activated)
            instrumentation.waitForIdleSync()
            val focused = requireNotNull(scan("Send")).reading
            val focusedField = focused.targets.single { it.editable && it.focused }
            val draft = "Hello, this is a draft."
            assertEquals(SelectionResult.APPLIED, scan("Send", Selection(focused, focusedField, draft))?.outcome)
            instrumentation.runOnMainSync { assertEquals(draft, message.text.toString()) }
            assertEquals(1, clicks.get())
            val withDraft = requireNotNull(scan("Send")).reading
            assertTrue(withDraft.screen.lines.none { it.contains(draft) })
            val currentField = withDraft.choices().single { it.editable }
            assertEquals(SelectionResult.EXISTING_TEXT,
                scan("Send", Selection(withDraft, currentField, "Overwrite"))?.outcome)
            instrumentation.runOnMainSync { assertEquals(draft, message.text.toString()) }

            fun edit(text: String, mode: TextEditMode = TextEditMode.DRAFT): SelectionResult? {
                val reading = requireNotNull(scan("Send")).reading
                val field = reading.choices().single { it.editable }
                return scan("Send", Selection(reading, field, text, mode))?.outcome
            }

            val suffix = " See you soon."
            assertEquals(SelectionResult.APPLIED, edit(suffix, TextEditMode.APPEND))
            instrumentation.runOnMainSync { assertEquals(draft + suffix, message.text.toString()) }
            assertEquals(SelectionResult.APPLIED, edit("Replacement", TextEditMode.REPLACE))
            instrumentation.runOnMainSync { assertEquals("Replacement", message.text.toString()) }
            instrumentation.runOnMainSync { message.setText("Message") }
            assertEquals(SelectionResult.EXISTING_TEXT, edit(draft))
            instrumentation.runOnMainSync { assertEquals("Message", message.text.toString()) }
            instrumentation.runOnMainSync { message.setText("\u200B\u200E ") }
            assertEquals(SelectionResult.APPLIED, edit(draft))
            instrumentation.runOnMainSync { assertEquals(draft, message.text.toString()) }

            // Exercise the real Android Send control on the fixture, without contacting anyone.
            fun messageScan(action: MessageAction): ScanResult? {
                val root = requireNotNull(automation.rootInActiveWindow)
                try {
                    check(root.refresh())
                    return inspectTree(root, "Fixture", messageAction = action)
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
            instrumentation.runOnMainSync {
                (form.getChildAt(0) as TextView).text = "Fixture recipient"
                button.setOnClickListener { clicks.incrementAndGet(); message.text.clear() }
            }
            instrumentation.waitForIdleSync()
            assertNull(messageScan(MessageAction.Prepare("Someone else"))?.message)
            val prepared = requireNotNull(messageScan(MessageAction.Prepare("Fixture recipient"))?.message)
            assertEquals(draft, prepared.text)
            assertEquals(1, clicks.get())
            instrumentation.runOnMainSync { message.setText("Changed draft") }
            assertFalse(requireNotNull(messageScan(MessageAction.Send(prepared))).activated)
            assertEquals(1, clicks.get())
            instrumentation.runOnMainSync { message.setText(draft) }
            assertTrue(requireNotNull(messageScan(MessageAction.Send(prepared))).activated)
            instrumentation.waitForIdleSync()
            assertEquals(2, clicks.get())
            assertTrue(requireNotNull(messageScan(MessageAction.Verify(prepared))).activated)
            assertFalse(requireNotNull(messageScan(MessageAction.Send(prepared))).activated)

            instrumentation.runOnMainSync {
                form.addView(EditText(activity).apply {
                    hint = "Passphrase"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                })
                button.text = "Sign in"
            }
            assertNull(scan("Sign in"))

            val detail = "Delivery instructions were updated after the meeting. ".repeat(7) + "Pickup is at Birch Library."
            instrumentation.runOnMainSync {
                form.removeAllViews()
                repeat(4) { row ->
                    form.addView(LinearLayout(activity).apply {
                        repeat(10) { column ->
                            addView(TextView(activity).apply {
                                text = "Item ${row * 10 + column}"
                                textSize = 10f
                            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        }
                    })
                }
                form.addView(TextView(activity).apply {
                    text = detail
                    contentDescription = "Delivery note"
                    accessibilityPaneTitle = "Pickup details"
                })
            }
            val captured = requireNotNull(scan("Birch Library")).reading.screen.lines
            assertTrue("Capture includes labels after the first 32", "Item 39" in captured)
            assertTrue("Capture preserves the end of a long node", detail in captured)
            assertTrue("Capture includes descriptions and pane titles", captured.containsAll(listOf("Delivery note", "Pickup details")))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
