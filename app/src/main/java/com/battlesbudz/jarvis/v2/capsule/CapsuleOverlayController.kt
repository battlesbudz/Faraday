// Adapted from Mika's CapsuleController/CapsuleContent (Wang Zan, Apache-2.0).
// Faraday window ownership, state ports, task actions, and user-facing copy are new or changed.
package com.battlesbudz.jarvis.v2.capsule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.PowerManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.KeyEvent
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.os.Handler
import android.os.Looper
import android.app.KeyguardManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** App-owned values and actions. This package deliberately has no JarvisRuntime dependency. */
data class CapsuleOverlayPorts(
    val journal: StateFlow<com.battlesbudz.jarvis.v2.actions.ToolTaskJournal?>,
    val busy: StateFlow<Boolean>,
    val activityVisible: StateFlow<Boolean>,
    val serviceAvailable: StateFlow<Boolean>,
    val operatedRun: StateFlow<com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State?>,
    val agentActivity: StateFlow<com.battlesbudz.jarvis.v2.presentation.AgentActivitySnapshot?>,
    val currentConversationId: () -> String,
    val sendCurrent: (String, com.battlesbudz.jarvis.v2.chat.ChatAttachment?) -> String?,
    val taskAction: (String, Long, String) -> Unit,
    val cancelGroup: (String) -> Unit,
    val stopScreen: () -> Unit,
    val stopOperated: () -> Unit,
    val captureScreenshot: () -> com.battlesbudz.jarvis.v2.chat.ChatAttachment?,
)

/** Mika-derived overlay behavior adapted to Faraday's journal ports. */
object CapsuleOverlayController {
    private var context: Context? = null
    private var ports: CapsuleOverlayPorts? = null
    private var scope: CoroutineScope? = null
    private var collector: Job? = null
    private var manager: WindowManager? = null
    private var dockWindow: View? = null
    private var cardWindow: View? = null
    private var dockParams: WindowManager.LayoutParams? = null
    private var cardParams: WindowManager.LayoutParams? = null
    private var failureLatched = false
    private var cardOpen = false
    private var dockSide = CapsuleDockSide.Left
    private var isScreenInteractive = true
    private var screenReceiver: BroadcastReceiver? = null
    private var dragStart: FloatArray? = null
    private var dockDragged = false
    private var attachment: com.battlesbudz.jarvis.v2.chat.ChatAttachment? = null
    private var pendingTap: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Synchronized
    fun start(context: Context, ports: CapsuleOverlayPorts) {
        this.context = context.applicationContext
        this.ports = ports
        if (scope != null) return
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        registerScreenReceiver(context.applicationContext)
        collector = scope?.launch {
            merge(ports.journal.map { Unit }, ports.busy.map { Unit }, ports.activityVisible.map { Unit },
                ports.serviceAvailable.map { Unit }, ports.operatedRun.map { Unit }, ports.agentActivity.map { Unit })
                .collect { refresh() }
        }
        refresh()
    }

    @Synchronized
    fun stop() {
        collector?.cancel(); collector = null
        scope?.cancel(); scope = null
        runCatching { screenReceiver?.let { context?.unregisterReceiver(it) } }
        screenReceiver = null
        removeAll()
        ports = null
        context = null
    }

    @Synchronized
    fun refresh() {
        val ctx = context ?: return
        val p = ports ?: return
        if (failureLatched || CapsuleSettings.mode(ctx) == CapsuleMode.Off || p.activityVisible.value ||
            !isScreenInteractive || !p.serviceAvailable.value || !CapsuleSettings.overlayAllowed(ctx)) {
            removeAll(); return
        }
        val runs = CapsuleFaradayProjection.project(p.journal.value, System.currentTimeMillis()).toMutableList()
        p.operatedRun.value?.let { operated -> runs += CapsuleRun(
            key = "operated:${operated.startedAtMs}", conversationId = p.currentConversationId(),
            status = if (operated.stopRequested) CapsuleRunStatus.Held else CapsuleRunStatus.Running,
            goal = operated.recipeName, message = operated.appLabel, narration = "Working in ${operated.appLabel}",
            onScreen = true, result = "", exchange = operated, startedAtMs = operated.startedAtMs,
        ) }
        p.agentActivity.value?.let { activity ->
            if (activity.kind != com.battlesbudz.jarvis.v2.presentation.AgentActivityKind.ERROR &&
                runs.none { it.conversationId == activity.conversationId && it.status == CapsuleRunStatus.Running }) {
                runs += CapsuleRun("agent:${activity.operationId}", activity.conversationId, CapsuleRunStatus.Running,
                    goal = activity.label, narration = activity.label)
            }
        }
        if (p.busy.value && runs.none { it.conversationId == p.currentConversationId() && it.status == CapsuleRunStatus.Running }) {
            runs += CapsuleRun("chat-busy", p.currentConversationId(), CapsuleRunStatus.Running,
                goal = "Working", narration = "Working on your message")
        }
        val inputs = CapsuleInputs(runs, CapsuleSettings.mode(ctx), serviceAvailable = true,
            cardOpen = cardOpen, faradayInForeground = false, screenInteractive = true)
        val model = MODEL
        val shown = model.update(inputs, System.currentTimeMillis()) as? CapsuleView.Shown
        if (shown == null) { removeAll(); return }
        try {
            ensureDock(ctx)
            updateDock(shown)
            if (cardOpen) updateCard(ctx)
        } catch (_: RuntimeException) {
            failureLatched = true
            removeAll()
        }
    }

    private fun ensureDock(ctx: Context) {
        if (dockWindow != null) return
        manager = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        dockSide = CapsuleSettings.side(ctx)
        val view = TextView(ctx).apply {
            text = "F"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(0xffffffff.toInt())
            contentDescription = "Faraday capsule. Double tap to show the current screen in the conversation. Swipe up to change sides."
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            background = shape(0xff212126.toInt(), 24)
            setOnTouchListener(::dragDock)
            setTag("capsule-ball")
        }
        val params = WindowManager.LayoutParams(dp(ctx, 56), dp(ctx, 56),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (dockSide == CapsuleDockSide.Left) dp(ctx, 8) else ctx.resources.displayMetrics.widthPixels - dp(ctx, 64)
            y = (ctx.resources.displayMetrics.heightPixels * CapsuleSettings.dockHeight(ctx)).toInt()
        }
        manager?.addView(view, params)
        dockWindow = view
        dockParams = params
    }

    private fun updateDock(view: CapsuleView.Shown) {
        val dock = dockWindow as? TextView ?: return
        dockParams?.let { params ->
            val width = if (view.pill) minOf(dp(context ?: return, 300), (context?.resources?.displayMetrics?.widthPixels ?: 400) * 3 / 5) else dp(context ?: return, 56)
            if (params.width != width) { params.width = width; runCatching { manager?.updateViewLayout(dock, params) } }
        }
        dock.text = when {
            view.kind.needsYou -> "!"
            view.kind == CapsuleKind.Done -> "✓"
            view.kind == CapsuleKind.Failed -> "!"
            view.kind == CapsuleKind.Cancelled -> "■"
            else -> "F"
        }
        if (view.pill) dock.text = "F   ${view.text}"
        dock.contentDescription = when {
            view.kind.needsYou -> "Faraday needs you: ${view.text}. Open capsule."
            view.kind.active -> "Faraday is working. ${view.text}. Open capsule."
            else -> "Faraday. ${view.text}. Open capsule."
        }
        dock.alpha = if (view.kind == CapsuleKind.Idle && !view.pill && !cardOpen) 0.65f else 1f
        dock.background = shape(if (view.kind.needsYou) 0xffb45a19.toInt() else 0xff25252b.toInt(), 28)
    }

    private fun onTap() {
        if (cardOpen) { collapse(); return }
        if (pendingTap != null) {
            pendingTap?.let(mainHandler::removeCallbacks)
            pendingTap = null
            val p = ports ?: return
            val ctx = context ?: return
            val current = p.currentConversationId()
            val shown = MODEL.update(CapsuleInputs(CapsuleFaradayProjection.project(p.journal.value,
                System.currentTimeMillis()), CapsuleSettings.mode(ctx), serviceAvailable = true),
                System.currentTimeMillis()) as? CapsuleView.Shown
            if (CapsuleTargetSelection.doubleTap(shown?.kind) == CapsuleDoubleTapAction.Expand) { expand(); return }
            if (current.isNotBlank()) {
                remove(cardWindow); cardWindow = null
                remove(dockWindow); dockWindow = null; manager = null
                val shot = runCatching { p.captureScreenshot() }.getOrNull()
                val message = if (shot == null) "Could not capture the screen." else p.sendCurrent("What is on my screen?", shot)
                    ?: "Screen sent"
                refresh()
                flashNote(message)
            } else expand()
        } else {
            val action = Runnable { pendingTap = null; expand() }
            pendingTap = action
            mainHandler.postDelayed(action, ViewConfiguration.getDoubleTapTimeout().toLong())
        }
    }

    private fun flashNote(message: String) {
        val ctx = context ?: return
        if (failureLatched || !CapsuleSettings.overlayAllowed(ctx)) return
        val view = TextView(ctx).apply {
            text = message.take(64); gravity = Gravity.CENTER; setTextColor(-1); textSize = 14f
            background = shape(0xe6212126.toInt(), 24); contentDescription = message
        }
        val params = WindowManager.LayoutParams(dp(ctx, 240), dp(ctx, 56),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(ctx, 80) }
        runCatching { manager?.addView(view, params); mainHandler.postDelayed({ remove(view); refresh() }, 1_500) }
    }

    private fun expand() {
        val ctx = context ?: return
        if (cardOpen) return
        cardOpen = true
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
            background = shape(0xf21d1d22.toInt(), 22)
            setTag("capsule-card")
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { collapse(); true } else false
            }
        }
        val title = TextView(ctx).apply {
            textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(-1); setTag("capsule-header")
            setOnTouchListener(::dragCardHeader)
        }
        column.addView(title)
        val preview = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            maxHeight = dp(ctx, 180)
            setTag("capsule-preview")
            visibility = View.GONE
        }
        column.addView(preview)
        val body = TextView(ctx).apply { textSize = 14f; setTextColor(0xffdddddf.toInt()); setPadding(0, dp(ctx, 8), 0, dp(ctx, 8)); setTag("capsule-body") }
        column.addView(body)
        val controls = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; setTag("capsule-actions") }
        column.addView(controls)
        val params = WindowManager.LayoutParams(
            minOf(dp(ctx, 340), ctx.resources.displayMetrics.widthPixels - dp(ctx, 24)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (ctx.resources.displayMetrics.heightPixels * CapsuleSettings.cardTop(ctx)).toInt()
        }
        try {
            manager?.addView(column, params)
            cardWindow = column; cardParams = params
            column.setOnTouchListener { _, event -> if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) collapse(); false }
            fillCard(ctx, column)
            if (column.findViewWithTag<EditText>("capsule-field") != null) {
                setCardFocusable(true)
                column.requestFocus()
            }
            (dockWindow as? TextView)?.setOnClickListener { collapse() }
        } catch (_: RuntimeException) { cardOpen = false; throw RuntimeException("Capsule card window unavailable") }
        refresh()
    }

    private fun fillCard(ctx: Context, root: LinearLayout) {
        val p = ports ?: return
        val runs = CapsuleFaradayProjection.project(p.journal.value, System.currentTimeMillis())
        val idle = runs.isEmpty()
        val card = CapsuleCards.of(runs.map(MODEL::cardRunOf), idle = if (idle) CapsuleIdleTarget(
            p.currentConversationId(), "Faraday", current = true) else null) ?: return
        val elapsed = card.run?.startedAt?.let { at ->
            val seconds = ((System.currentTimeMillis() - at).coerceAtLeast(0) / 1_000)
            " · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
        }.orEmpty()
        root.findViewWithTag<TextView>("capsule-header")?.text = (card.title.ifBlank { "Faraday" } + elapsed)
        val body = root.findViewWithTag<TextView>("capsule-body")
        val draft = root.findViewWithTag<EditText>("capsule-field")?.text?.toString().orEmpty()
        root.findViewWithTag<EditText>("capsule-field")?.let(root::removeView)
        val preview = root.findViewWithTag<ImageView>("capsule-preview")
        val operated = card.run?.run?.exchange as? com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State
        if (operated?.bitmap != null) {
            preview?.setImageBitmap(operated.bitmap)
            preview?.visibility = View.VISIBLE
        } else preview?.visibility = View.GONE
        body?.text = buildString {
            append(card.body.ifBlank { card.run?.line ?: "Ready when you are." })
            if (card.queueAhead > 0) append("\nWaiting behind ${card.queueAhead} task${if (card.queueAhead == 1) "" else "s"}.")
            if (card.steps.isNotEmpty()) card.steps.take(CapsuleCards.MAX_STEPS).forEachIndexed { index, step -> append("\n${index + 1}. $step") }
        }
        val actions = root.findViewWithTag<LinearLayout>("capsule-actions") ?: return
        actions.removeAllViews()
        val selectedCardRun = card.run?.run
        root.findViewWithTag<TextView>("capsule-attachment")?.let { root.removeView(it) }
        attachment?.let { attached ->
            val chip = TextView(ctx).apply {
                text = "Screen attached    Remove"; setTextColor(-1); setPadding(dp(ctx, 8), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6))
                setTag("capsule-attachment"); contentDescription = "Screen image attached. Tap to remove."
                setOnClickListener { com.battlesbudz.jarvis.v2.chat.ChatMediaStore.discard(ctx, attached); attachment = null; fillCard(ctx, root) }
            }
            root.addView(chip, root.indexOfChild(actions))
        }
        if (card.content == CapsuleContentKind.Confirm) {
            val approval = selectedCardRun?.approvalPayload as? com.battlesbudz.jarvis.v2.actions.ActionApprovalRequest
            approval?.let {
                val run = selectedCardRun ?: return@let
                val attemptId = run.approvalAttemptId(it.id)
                val generation = run.exchangeGeneration(attemptId)
                if (attemptId.isNotBlank()) {
                    button(ctx, "Deny", "capsule-deny") { p.taskAction(attemptId, generation, "deny") }.also(actions::addView)
                    button(ctx, "Approve", "capsule-approve") { p.taskAction(attemptId, generation, "approve") }.also(actions::addView)
                }
            }
        }
        val stoppable = selectedCardRun?.exchange is com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State ||
            selectedCardRun?.exchange is com.battlesbudz.jarvis.v2.actions.ToolTaskGroup
        if (card.stopKey != null && stoppable) button(ctx, "Stop", "capsule-stop") {
            if (selectedCardRun?.exchange is com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State) p.stopOperated()
            else selectedCardRun?.key?.let(p.cancelGroup)
            refresh()
        }.also(actions::addView)
        card.input?.let { inputKind ->
            val field = EditText(ctx).apply {
                hint = when (inputKind) { CapsuleInputKind.Steer -> "Guide this task"; CapsuleInputKind.Answer -> "Your answer"; else -> "Message Faraday" }
                maxLines = 3; setTag("capsule-field")
                setOnFocusChangeListener { _, focused -> setCardFocusable(focused) }
                setText(draft)
            }
            root.addView(field, root.indexOfChild(actions))
            button(ctx, "Send", "capsule-send") {
                val decision = CapsuleFaradayProjection.routeInput(inputKind, p.busy.value,
                    card.conversationId == p.currentConversationId())
                val message = field.text.toString().trim()
                if (message.isNotEmpty()) {
                    val result = when (decision) {
                        CapsuleFaradayProjection.InputDecision.SendCurrent -> p.sendCurrent(message, attachment)
                        is CapsuleFaradayProjection.InputDecision.Busy -> decision.message
                        is CapsuleFaradayProjection.InputDecision.Error -> decision.message
                    }
                    if (result == null) { attachment = null; collapse() } else body?.text = result
                }
            }.also(actions::addView)
            button(ctx, "Add screen", "capsule-camera") {
                remove(cardWindow); cardWindow = null
                remove(dockWindow); dockWindow = null; manager = null
                val captured = runCatching { p.captureScreenshot() }.getOrNull()
                cardOpen = false
                refresh()
                expand()
                if (captured == null) (cardWindow as? LinearLayout)?.findViewWithTag<TextView>("capsule-body")?.text = "Could not capture the screen."
                else {
                    attachment?.let { com.battlesbudz.jarvis.v2.chat.ChatMediaStore.discard(ctx, it) }
                    attachment = captured
                    (cardWindow as? LinearLayout)?.let { fillCard(ctx, it) }
                }
            }.also(actions::addView)
        }
        button(ctx, "Close", "capsule-close", ::collapse).also(actions::addView)
    }

    private fun com.battlesbudz.jarvis.v2.capsule.CapsuleRun.exchangeGeneration(attemptId: String): Long =
        (exchange as? com.battlesbudz.jarvis.v2.actions.ToolTaskGroup)?.let { group ->
            ports?.journal?.value?.attempts?.firstOrNull { it.id == attemptId && it.groupId == group.id }?.generation
        } ?: 0L

    private fun com.battlesbudz.jarvis.v2.capsule.CapsuleRun.approvalAttemptId(approvalId: String): String =
        (exchange as? com.battlesbudz.jarvis.v2.actions.ToolTaskGroup)?.let { group ->
            ports?.journal?.value?.attempts?.firstOrNull { it.groupId == group.id && it.approvalId == approvalId }?.id
        }.orEmpty()

    private fun button(ctx: Context, label: String, tag: String, action: () -> Unit) = Button(ctx).apply {
        text = label; setTag(tag); setOnClickListener { action() }
    }

    private fun collapse() {
        cardOpen = false
        setCardFocusable(false)
        remove(cardWindow); cardWindow = null; cardParams = null
        clearAttachment()
        (dockWindow as? TextView)?.setOnClickListener { expand() }
        refresh()
    }

    private fun setCardFocusable(focusable: Boolean) {
        val card = cardWindow ?: return
        val params = cardParams ?: return
        val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        params.flags = if (focusable) params.flags and flag.inv() else params.flags or flag
        runCatching { manager?.updateViewLayout(card, params) }
    }

    private fun dragDock(view: View, event: MotionEvent): Boolean {
        val params = dockParams ?: return false
        val ctx = context ?: return false
        val wm = manager ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dockDragged = false; dragStart = floatArrayOf(event.rawX, event.rawY, params.x.toFloat(), params.y.toFloat()); return true }
            MotionEvent.ACTION_MOVE -> {
                val state = dragStart ?: return true
                if (kotlin.math.hypot((event.rawX - state[0]).toDouble(), (event.rawY - state[1]).toDouble()) > dp(ctx, 8)) dockDragged = true
                if (!dockDragged) return true
                params.x = (state[2] + event.rawX - state[0]).toInt(); params.y = (state[3] + event.rawY - state[1]).toInt()
                runCatching { wm.updateViewLayout(view, params) }; return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dockDragged) { onTap(); return true }
                dockSide = if (event.rawX < ctx.resources.displayMetrics.widthPixels / 2f) CapsuleDockSide.Left else CapsuleDockSide.Right
                params.x = if (dockSide == CapsuleDockSide.Left) dp(ctx, 8) else ctx.resources.displayMetrics.widthPixels - dp(ctx, 64)
                CapsuleSettings.setDock(ctx, dockSide, params.y.toFloat() / ctx.resources.displayMetrics.heightPixels)
                runCatching { wm.updateViewLayout(view, params) }; return true
            }
        }
        return true
    }

    private fun dragCardHeader(view: View, event: MotionEvent): Boolean {
        val params = cardParams ?: return false
        val ctx = context ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dragStart = floatArrayOf(event.rawY, params.y.toFloat()); return true }
            MotionEvent.ACTION_MOVE -> {
                val state = dragStart ?: return true
                params.y = (state[1] + event.rawY - state[0]).toInt().coerceIn(0, ctx.resources.displayMetrics.heightPixels - dp(ctx, 100))
                runCatching { cardWindow?.let { manager?.updateViewLayout(it, params) } }; return true
            }
            MotionEvent.ACTION_UP -> {
                CapsuleSettings.setCardTop(ctx, params.y.toFloat() / ctx.resources.displayMetrics.heightPixels)
                return true
            }
        }
        return true
    }

    private fun registerScreenReceiver(ctx: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                isScreenInteractive = power.isInteractive && !keyguard.isKeyguardLocked
                refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") ctx.registerReceiver(receiver, filter)
        screenReceiver = receiver
        val power = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguard = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        isScreenInteractive = power.isInteractive && !keyguard.isKeyguardLocked
    }

    private fun updateCard(ctx: Context) {
        val root = cardWindow as? LinearLayout ?: return
        fillCard(ctx, root)
    }

    private fun removeAll() {
        remove(cardWindow); cardWindow = null; remove(dockWindow); dockWindow = null; manager = null; cardOpen = false
        clearAttachment()
    }
    private fun clearAttachment() {
        val attached = attachment ?: return
        context?.let { com.battlesbudz.jarvis.v2.chat.ChatMediaStore.discard(it, attached) }
        attachment = null
    }
    private fun remove(view: View?) { if (view != null) runCatching { manager?.removeView(view) } }
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }
    private fun dp(ctx: Context, value: Int) = (value * ctx.resources.displayMetrics.density).toInt()

    private val MODEL = CapsuleModel()
}
