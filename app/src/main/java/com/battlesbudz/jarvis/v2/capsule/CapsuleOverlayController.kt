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

/** App-owned values and actions, passed in through composition ports. */
data class CapsuleOverlayPorts(
    val journal: StateFlow<com.battlesbudz.jarvis.v2.actions.ToolTaskJournal?>,
    val busy: StateFlow<Boolean>,
    val activityVisible: StateFlow<Boolean>,
    val serviceAvailable: StateFlow<Boolean>,
    val operatedRun: StateFlow<com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State?>,
    val producers: StateFlow<CapsuleProducerSnapshot>,
    val takeOver: (String, Long) -> Boolean,
    val handBack: (String) -> Boolean,
    val cancelTakeover: (String) -> Boolean,
    val answer: (String, String) -> Boolean,
    val cancelQuestion: (String) -> Boolean,
    val agentActivity: StateFlow<com.battlesbudz.jarvis.v2.presentation.AgentActivitySnapshot?>,
    val currentConversationId: () -> String,
    val sendCurrent: (String, com.battlesbudz.jarvis.v2.chat.ChatAttachment?) -> String?,
    val sendTargeted: (String, String, com.battlesbudz.jarvis.v2.chat.ChatAttachment?) -> String?,
    val steer: (String, String?, String) -> String?,
    val taskAction: (String, Long, String) -> Unit,
    val cancelGroup: (String) -> Unit,
    val stopScreen: () -> Unit,
    val stopOperated: () -> Unit,
    val handBackOperated: () -> Unit = {},
    val captureScreenshot: () -> com.battlesbudz.jarvis.v2.chat.ChatAttachment?,
    val thread: StateFlow<com.battlesbudz.jarvis.v2.chat.ConversationThread>,
    val recentThreads: () -> List<com.battlesbudz.jarvis.v2.chat.ConversationThread>,
    val selectConversation: (String) -> Unit,
    val newConversation: () -> Unit,
    val recordVoice: suspend (onStatus: (String) -> Unit) -> ByteArray,
    val transcribeVoice: suspend (ByteArray, onStatus: (String) -> Unit) -> String,
    val finishVoice: () -> Unit,
    val keptPage: () -> KeptPageState?,
    val closeKeptPage: () -> Boolean,
)

/** Mika-derived overlay behavior adapted to Faraday's journal ports. */
object CapsuleOverlayController {
    private var context: Context? = null
    private var ports: CapsuleOverlayPorts? = null
    private var scope: CoroutineScope? = null
    private var collector: Job? = null
    private var manager: WindowManager? = null
    private var dockWindow: View? = null
    private var handedOverWindow: View? = null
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
    private var threadLoaded = CapsuleInteraction.THREAD_PAGE_SIZE
    private var pressedAt = 0L
    private var lastTouchedAt = android.os.SystemClock.uptimeMillis()
    private var voiceJob: Job? = null
    private var voiceRelease: kotlinx.coroutines.CompletableDeferred<CapsuleVoiceDrop>? = null
    private var voiceStarted = false
    private var voicePanel: View? = null
    private var voiceDim: View? = null
    private var noteJob: Job? = null
    private var noteWindow: View? = null
    private var displayedView: CapsuleView.Shown? = null
    private var dockWidthEpoch = Int.MIN_VALUE
    private var widestPillWidth = 0
    private var previewZoomed = false
    private val previewGate = CapsulePreviewGate<android.graphics.Bitmap>(sameFrame = ::sameCapsuleBitmap)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val changeSideAction = View.generateViewId()
    private val startVoice = Runnable { beginVoice() }
    private var fadeScheduled = false
    private val fadeRefresh = Runnable { fadeScheduled = false; refresh() }
    private val keptTick = Runnable { refresh() }
    private val voiceMaximum = Runnable {
        if (voiceStarted) finishVoice(0f, 0f, CapsuleVoice.MAX_HOLD_MS, CapsuleVoiceDrop.Send)
    }

    @Synchronized
    fun start(context: Context, ports: CapsuleOverlayPorts) {
        this.context = context.applicationContext
        this.ports = ports
        if (scope != null) return
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        registerScreenReceiver(context.applicationContext)
        collector = scope?.launch {
            merge(ports.journal.map { Unit }, ports.busy.map { Unit }, ports.activityVisible.map { Unit },
                ports.serviceAvailable.map { Unit }, ports.operatedRun.map { Unit }, ports.producers.map { Unit }, ports.agentActivity.map { Unit }, ports.thread.map { Unit })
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
        remove(handedOverWindow); handedOverWindow = null
        ports = null
        context = null
    }

    @Synchronized
    fun refresh() {
        val ctx = context ?: return
        val p = ports ?: return
        val keptState = p.keptPage()
        if (failureLatched || CapsuleSettings.mode(ctx) == CapsuleMode.Off || p.activityVisible.value ||
            !isScreenInteractive || !p.serviceAvailable.value || !CapsuleSettings.overlayAllowed(ctx)) {
            removeAll(); return
        }
        val runs = CapsuleFaradayProjection.withProducers(CapsuleFaradayProjection.project(p.journal.value, System.currentTimeMillis()), p.producers.value).toMutableList()
        mainHandler.removeCallbacks(keptTick)
        if (cardOpen && keptState != null) mainHandler.postDelayed(keptTick, 30_000L)
        p.operatedRun.value?.let { operated -> runs += CapsuleFaradayProjection.operated(operated, p.currentConversationId()) }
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
            cardOpen = cardOpen, faradayInForeground = false, screenInteractive = true,
            kept = keptState?.let { state -> state.page.let { record -> KeptPage(
                conversationId = record.conversationId, payload = record.lastPreview, id = record.id,
                runKey = record.runKey, goal = record.goal, host = record.host, url = record.url,
                title = record.title, keptAtMs = record.keptAtMs, closesAtMs = record.closesAtMs,
                remainingMs = state.remainingMs) } })
        val model = MODEL
        val shown = model.update(inputs, System.currentTimeMillis()) as? CapsuleView.Shown
        if (shown == null) { removeAll(); return }
        if (shown.kind == CapsuleKind.HandedOver && voiceStarted) {
            ports?.finishVoice(); voiceJob?.cancel(); endVoice()
        }
        try {
            if (shown.kind == CapsuleKind.HandedOver) {
                if (cardOpen) { remove(cardWindow); cardWindow = null; cardOpen = false }
                remove(dockWindow); dockWindow = null; dockParams = null
                showHandedOverBar(ctx)
            } else {
                remove(handedOverWindow); handedOverWindow = null
                ensureDock(ctx)
                updateDock(shown)
            }
            if (cardOpen) updateCard(ctx)
        } catch (_: RuntimeException) {
            failureLatched = true
            removeAll()
        }
    }

    private fun showHandedOverBar(ctx: Context) {
        if (handedOverWindow != null) return
        val p = ports ?: return
        val wait = p.producers.value.takeovers.firstOrNull { it.stage == TakeoverStage.HandedOver } ?: return
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 8), dp(ctx, 6))
            background = shape(0xf2212126.toInt(), 18)
        }
        val label = TextView(ctx).apply {
            text = "You’re in control · ${wait.message}"
            textSize = 13f; setTextColor(-1); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        bar.addView(label, LinearLayout.LayoutParams(0, dp(ctx, 36), 1f))
        button(ctx, "Stop", "capsule-bar-stop") { p.cancelTakeover(wait.id); refresh() }.also(bar::addView)
        button(ctx, "Hand back", "capsule-bar-hand-back") { p.handBack(wait.id); refresh() }.also(bar::addView)
        val params = WindowManager.LayoutParams(
            (ctx.resources.displayMetrics.widthPixels - dp(ctx, 32)).coerceAtLeast(dp(ctx, 200)), dp(ctx, 48),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(ctx, 32) }
        manager = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        runCatching { manager?.addView(bar, params); handedOverWindow = bar }
            .onFailure { failureLatched = true }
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
            contentDescription = "Faraday capsule. Double tap to send the screen; hold to talk; tap to open. Use Change capsule side to move it."
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            background = shape(0xff212126.toInt(), 24)
            setOnTouchListener(::dragDock)
            setTag("capsule-ball")
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        changeSideAction, "Change capsule side"))
                }
                override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                    if (action == changeSideAction) {
                        swapDockSide(); return true
                    }
                    return super.performAccessibilityAction(host, action, args)
                }
            }
        }
        val params = WindowManager.LayoutParams(dp(ctx, 40), dp(ctx, 40),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (dockSide == CapsuleDockSide.Left) dp(ctx, 8) else ctx.resources.displayMetrics.widthPixels - dp(ctx, 48)
            y = (ctx.resources.displayMetrics.heightPixels * CapsuleSettings.dockHeight(ctx)).toInt()
        }
        manager?.addView(view, params)
        dockWindow = view
        dockParams = params
    }

    private fun updateDock(view: CapsuleView.Shown) {
        displayedView = view
        val dock = dockWindow as? TextView ?: return
        val ctx = context ?: return
        dockParams?.let { params ->
            if (dockWidthEpoch != view.widthEpoch) { dockWidthEpoch = view.widthEpoch; widestPillWidth = dp(ctx, 40) }
            val maxWidth = minOf(dp(ctx, 300), ctx.resources.displayMetrics.widthPixels * 3 / 5)
            val targetWidth = (dock.paint.measureText(if (view.pill) "F   ${view.text}" else "F").toInt() + dp(ctx, 36))
                .coerceIn(dp(ctx, 40).coerceAtMost(maxWidth), maxWidth)
            if (view.pill) widestPillWidth = maxOf(widestPillWidth, targetWidth)
            val width = if (view.pill) widestPillWidth else dp(ctx, 40)
            if (params.width != width || params.height != dp(ctx, 40)) {
                val morph = view.pill || params.width != dp(ctx, 40)
                params.width = width; params.height = dp(ctx, 40)
                if (dockSide == CapsuleDockSide.Right) params.x = ctx.resources.displayMetrics.widthPixels - width - dp(ctx, 8)
                runCatching { manager?.updateViewLayout(dock, params) }
                if (morph && !voiceStarted) {
                    dock.animate().cancel(); dock.scaleX = 0.96f
                    dock.animate().scaleX(1f).setDuration(260).start()
                }
            }
        }
        dock.text = when {
            view.count >= 2 -> "F  ${view.count}"
            view.kind.needsYou -> "!"
            view.kind == CapsuleKind.Done -> "✓"
            view.kind == CapsuleKind.Failed -> "!"
            view.kind == CapsuleKind.Cancelled -> "■"
            view.kind == CapsuleKind.KeptPage -> "●"
            else -> "F"
        }
        if (view.pill) dock.text = "F   ${view.text}"
        dock.contentDescription = when {
            view.kind.needsYou -> "Faraday needs you${if (view.needCount > 1) ", ${view.needCount} items" else ""}: ${view.text}. Double tap to send the screen; hold to talk; use Change capsule side to move it."
            view.kind == CapsuleKind.Done -> "Faraday finished. Double tap to send the screen; hold to talk; tap to open."
            view.kind == CapsuleKind.Failed -> "Faraday could not finish. Double tap to send the screen; hold to talk; tap to open."
            view.kind == CapsuleKind.Cancelled -> "Faraday stopped. Double tap to send the screen; hold to talk; tap to open."
            view.kind.active -> "Faraday is working. ${view.text}. Double tap to send the screen; hold to talk; tap to open."
            else -> "Faraday. ${view.text}. Hold to talk; tap to open."
        }
        val iconAlpha = CapsuleInteraction.alpha(android.os.SystemClock.uptimeMillis(), lastTouchedAt,
            view.kind, view.pill, cardOpen)
        if (view.kind == CapsuleKind.Idle && !view.pill && !cardOpen && !fadeScheduled) {
            fadeScheduled = true
            mainHandler.postDelayed(fadeRefresh, (lastTouchedAt + CapsuleInteraction.IDLE_FADE_DELAY_MS - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0))
        }
        val ring = CapsuleInteraction.ring(view.kind)
        val baseColor = if (view.kind.needsYou) 0xffb45a19.toInt() else 0xff25252b.toInt()
        val bg = shape(if (iconAlpha < 1f) (baseColor and 0x00ffffff) or (0x66 shl 24) else baseColor, 28)
        when (ring) {
            CapsuleRing.NeedsYou -> bg.setStroke(dp(ctx, 2), 0xffffa23a.toInt())
            CapsuleRing.Running -> bg.setStroke(dp(ctx, 2), 0xff76a9ff.toInt())
            CapsuleRing.Held -> bg.setStroke(dp(ctx, 2), 0xff98989f.toInt())
            CapsuleRing.None -> CapsuleInteraction.badge(view.kind, view.count)
        }
        dock.background = bg
        dock.alpha = 1f
        dock.setTextColor(if (iconAlpha < 1f) 0x66ffffff else 0xffffffff.toInt())
        dock.setScaleX(if (voiceStarted) 1.06f else 1f); dock.setScaleY(if (voiceStarted) 1.06f else 1f)
    }

    private fun onTap() {
        if (voiceStarted || voiceJob?.isActive == true) return
        if (cardOpen) { collapse(); return }
        if (pendingTap != null) {
            pendingTap?.let(mainHandler::removeCallbacks)
            pendingTap = null
            val p = ports ?: return
            val current = p.currentConversationId()
            if (CapsuleTargetSelection.doubleTap(displayedView?.kind) == CapsuleDoubleTapAction.Expand) { expand(); return }
            if (current.isNotBlank()) {
                remove(cardWindow); cardWindow = null
                remove(dockWindow); dockWindow = null; manager = null
                val shot = runCatching { p.captureScreenshot() }.getOrNull()
                val target = (displayedView as? CapsuleView.Shown)?.conversationId
                    ?.takeIf { p.busy.value } ?: p.currentConversationId()
                val message = if (shot == null) "Could not capture the screen." else
                    (if (target != p.currentConversationId() || p.busy.value)
                        p.sendTargeted(target, "What is on my screen?", shot)
                    else p.sendCurrent("What is on my screen?", shot)) ?: "Screen sent"
                refresh()
                if (shot != null) flashScreenshot()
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
        noteWindow?.let(::remove)
        runCatching { manager?.addView(view, params) }
        noteWindow = view
        noteJob?.cancel()
        noteJob = scope?.launch {
            kotlinx.coroutines.delay(if (message.startsWith("Sent:") || message == "Screen sent") 1_500 else if (message.contains("hear", true)) 2_000 else 3_500)
            remove(view); if (noteWindow === view) noteWindow = null; refresh()
        }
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
            contentDescription = "Screen preview. Tap to zoom."
            setOnClickListener {
                previewZoomed = !previewZoomed
                scaleType = if (previewZoomed) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                contentDescription = if (previewZoomed) "Zoomed screen preview. Tap to fit." else "Screen preview. Tap to zoom."
            }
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
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        try {
            manager?.addView(column, params)
            cardWindow = column; cardParams = params
            column.viewTreeObserver.addOnGlobalLayoutListener {
                val activeParams = cardParams ?: return@addOnGlobalLayoutListener
                val visibleFrame = android.graphics.Rect()
                column.getWindowVisibleDisplayFrame(visibleFrame)
                val screenHeight = ctx.resources.displayMetrics.heightPixels
                val imeHeight = screenHeight - visibleFrame.bottom
                val top = if (imeHeight > dp(ctx, 120)) (visibleFrame.bottom - column.height).coerceAtLeast(visibleFrame.top)
                    else (screenHeight * CapsuleSettings.cardTop(ctx)).toInt()
                if (activeParams.y != top) {
                    activeParams.y = top
                    runCatching { manager?.updateViewLayout(column, activeParams) }
                }
            }
            column.setOnTouchListener { _, event -> if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) collapse(); false }
            fillCard(ctx, column)
            (dockWindow as? TextView)?.setOnClickListener { collapse() }
        } catch (_: RuntimeException) { cardOpen = false; throw RuntimeException("Capsule card window unavailable") }
        refresh()
    }

    private fun fillCard(ctx: Context, root: LinearLayout) {
        val p = ports ?: return
        val runs = CapsuleFaradayProjection.withProducers(CapsuleFaradayProjection.project(p.journal.value, System.currentTimeMillis()), p.producers.value)
        val idle = runs.isEmpty()
        val recent = p.recentThreads().firstOrNull { it.id != p.currentConversationId() }
        val target = CapsuleIdle.select(
            com.battlesbudz.jarvis.v2.capsule.CurrentCapsuleChat(p.currentConversationId(), p.thread.value.title),
            recent?.let { com.battlesbudz.jarvis.v2.capsule.CurrentCapsuleChat(it.id, it.title) },
        )
        val keptState = p.keptPage()
        val kept = keptState?.let { state -> state.page.let { record -> KeptPage(
            record.conversationId, record.lastPreview, record.id, record.runKey, record.goal, record.host,
            record.url, record.title, record.keptAtMs, record.closesAtMs, state.remainingMs) } }
        val card = CapsuleCards.of(runs.map(MODEL::cardRunOf), idle = if (idle) target else null, kept = kept) ?: return
        val elapsed = card.run?.startedAt?.let { at ->
            val seconds = ((System.currentTimeMillis() - at).coerceAtLeast(0) / 1_000)
            " · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
        }.orEmpty()
        root.findViewWithTag<TextView>("capsule-header")?.text = (card.title.ifBlank { "Faraday" } + elapsed)
        val body = root.findViewWithTag<TextView>("capsule-body")
        val existingField = root.findViewWithTag<EditText>("capsule-field")
        val draft = existingField?.text?.toString().orEmpty()
        val hadFocus = existingField?.hasFocus() == true
        root.findViewWithTag<EditText>("capsule-field")?.let(root::removeView)
        val preview = root.findViewWithTag<ImageView>("capsule-preview")
        val operated = card.run?.run?.exchange as? com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State
        val frame = operated?.bitmap ?: (card.kept?.payload as? android.graphics.Bitmap)
        if (frame != null) {
            previewGate.offer(frame, android.os.SystemClock.uptimeMillis())?.let { preview?.setImageBitmap(it) }
            preview?.visibility = View.VISIBLE
        } else { previewGate.offer(null, android.os.SystemClock.uptimeMillis()); preview?.visibility = View.GONE }
        body?.text = buildString {
            if (card.content == CapsuleContentKind.Kept) {
                val page = card.kept
                append(page?.host.orEmpty())
                append("\nTime left: ${page?.remainingMs?.let(KeptPageCopy::duration).orEmpty()}")
                if (!page?.goal.isNullOrBlank()) append("\nFrom: ${page?.goal}")
            } else append(card.body.ifBlank { card.run?.line ?: "Ready when you are." })
            if (card.queueAhead > 0) append("\nWaiting behind ${card.queueAhead} task${if (card.queueAhead == 1) "" else "s"}.")
            if (card.steps.isNotEmpty()) card.steps.take(CapsuleCards.MAX_STEPS).forEachIndexed { index, step -> append("\n${index + 1}. $step") }
            card.options.forEachIndexed { index, option -> append("\n${index + 1}. $option") }
            if (card.queueBehind > 0) append("\n${CapsuleCopy.behind(card.queueBehind)}")
            val thread = p.thread.value
            if (thread.id == card.conversationId) {
                val start = CapsuleInteraction.threadStart(thread.messages.size, threadLoaded)
                thread.messages.drop(start).forEach { turn ->
                    append("\n\n${if (turn.role == "You") "You" else "Faraday"}: ${turn.text}")
                    if (turn.actions.isNotEmpty()) append("\nUsed: ${turn.actions.joinToString { it.name }}")
                }
            }
        }
        val actions = root.findViewWithTag<LinearLayout>("capsule-actions") ?: return
        actions.removeAllViews()
        val selectedCardRun = card.run?.run
        val thread = p.thread.value
        if (card.conversationId == thread.id && thread.messages.size > threadLoaded) {
            button(ctx, "Load earlier", "capsule-load-earlier") {
                threadLoaded = CapsuleInteraction.loadEarlier(thread.messages.size, threadLoaded)
                fillCard(ctx, root)
            }.also(actions::addView)
        }
        if (card.kind == CapsuleCardKind.Chat || card.kind == CapsuleCardKind.Idle) {
            if (card.kind == CapsuleCardKind.Idle && recent != null && recent.id != card.conversationId) {
                button(ctx, "Recent conversation", "capsule-recent-chat") {
                    if (!p.busy.value) p.selectConversation(recent.id)
                    else body?.text = "Wait for the current response to finish before opening another conversation."
                }.also(actions::addView)
            }
            button(ctx, "New conversation", "capsule-new-chat") {
                if (!p.busy.value) { p.newConversation(); threadLoaded = CapsuleInteraction.THREAD_PAGE_SIZE; fillCard(ctx, root) }
                else body?.text = "Wait for the current response to finish before starting a new conversation."
            }.also(actions::addView)
        }
        if (card.kind == CapsuleCardKind.Kept) {
            button(ctx, "Open conversation", "capsule-kept-open-chat") {
                card.conversationId?.let(p.selectConversation)
                threadLoaded = CapsuleInteraction.THREAD_PAGE_SIZE
                refresh()
            }.also(actions::addView)
            button(ctx, "Close page", "capsule-kept-close") { p.closeKeptPage(); collapse() }.also(actions::addView)
        }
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
                    button(ctx, "Approve once", "capsule-approve") { p.taskAction(attemptId, generation, "approve") }.also(actions::addView)
                }
            }
        }
        if (card.content == CapsuleContentKind.Question) {
            card.options.forEachIndexed { index, option ->
                button(ctx, option, "capsule-answer-$index") {
                    (selectedCardRun?.takeoverPayload as? QuestionWait)?.let { if (p.answer(it.id, option)) collapse() }
                }.also(actions::addView)
            }
        }
        (selectedCardRun?.takeoverPayload as? TakeoverWait)?.let { wait ->
            if (wait.stage == TakeoverStage.Waiting) {
                if (CapsuleFaradayProjection.canTakeOver(wait, p.producers.value))
                    button(ctx, "Take over", "capsule-takeover") { p.takeOver(wait.id, wait.waitKey); refresh() }.also(actions::addView)
                button(ctx, "Stop", "capsule-stop-wait") { p.cancelTakeover(wait.id); refresh() }.also(actions::addView)
            } else {
                button(ctx, "Hand back", "capsule-hand-back") { p.handBack(wait.id); refresh() }.also(actions::addView)
                button(ctx, "Stop", "capsule-stop-wait") { p.cancelTakeover(wait.id); refresh() }.also(actions::addView)
            }
        }
        (selectedCardRun?.takeoverPayload as? QuestionWait)?.let { wait ->
            button(ctx, "Stop", "capsule-stop-question") { p.cancelQuestion(wait.id); refresh() }.also(actions::addView)
        }
        val stoppable = selectedCardRun?.exchange is com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State ||
            selectedCardRun?.exchange is com.battlesbudz.jarvis.v2.actions.ToolTaskGroup
        val operatedState = selectedCardRun?.exchange as? com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State
        if (operatedState?.paused == true) button(ctx, if (operatedState.handedOver) "Hand back" else "Resume", "capsule-operated-hand-back") {
            p.handBackOperated(); refresh()
        }.also(actions::addView)
        if (card.stopKey != null && stoppable) button(ctx, "Stop", "capsule-stop") {
            if (selectedCardRun?.exchange is com.battlesbudz.jarvis.v2.display.OperatedRunWatch.State) p.stopOperated()
            else selectedCardRun?.key?.let(p.cancelGroup)
            refresh()
        }.also(actions::addView)
        card.input?.let { inputKind ->
            val field = EditText(ctx).apply {
                hint = when (inputKind) { CapsuleInputKind.Steer -> "Guide this task"; CapsuleInputKind.Answer -> "Your answer"; else -> "Message Faraday" }
                maxLines = 3; setTag("capsule-field")
                setOnFocusChangeListener { view, focused ->
                    setCardFocusable(focused)
                    if (focused) (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
                setOnKeyListener { _, keyCode, event ->
                    if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { collapse(); true } else false
                }
                setText(draft)
            }
            root.addView(field, root.indexOfChild(actions))
            if (hadFocus) {
                field.requestFocus()
                setCardFocusable(true)
            }
            val questionWait = selectedCardRun?.takeoverPayload as? QuestionWait
            button(ctx, if (questionWait != null) "Answer" else "Send",
                if (questionWait != null) "capsule-answer-free-text" else "capsule-send") {
                val message = field.text.toString().trim()
                if (message.isNotEmpty()) {
                    if (questionWait != null) {
                        if (p.answer(questionWait.id, message)) { field.text.clear(); collapse() }
                    } else {
                        val decision = CapsuleFaradayProjection.routeInput(inputKind, p.busy.value,
                            card.conversationId == p.currentConversationId())
                        val result = when (decision) {
                            CapsuleFaradayProjection.InputDecision.SendCurrent -> p.sendCurrent(message, attachment)
                            CapsuleFaradayProjection.InputDecision.SendTargeted -> p.sendTargeted(card.conversationId.orEmpty(), message, attachment)
                            CapsuleFaradayProjection.InputDecision.Steer -> p.steer(card.conversationId.orEmpty(), card.run?.run?.key, message)
                            CapsuleFaradayProjection.InputDecision.SelectThenSend -> {
                                card.conversationId?.let(p.selectConversation)
                                p.sendCurrent(message, attachment)
                            }
                            is CapsuleFaradayProjection.InputDecision.Busy -> decision.message
                            is CapsuleFaradayProjection.InputDecision.Error -> decision.message
                        }
                        if (result == null) { attachment = null; collapse() } else body?.text = result
                    }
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
                    flashScreenshot()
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
        (cardWindow?.findViewWithTag<EditText>("capsule-field"))?.let { field ->
            (context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.hideSoftInputFromWindow(field.windowToken, 0)
        }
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
            MotionEvent.ACTION_DOWN -> {
                lastTouchedAt = android.os.SystemClock.uptimeMillis()
                dockDragged = false; pressedAt = android.os.SystemClock.uptimeMillis()
                dragStart = floatArrayOf(event.rawX, event.rawY, params.x.toFloat(), params.y.toFloat())
                mainHandler.postDelayed(startVoice, CapsuleVoice.HOLD_TO_START_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val state = dragStart ?: return true
                if (kotlin.math.hypot((event.rawX - state[0]).toDouble(), (event.rawY - state[1]).toDouble()) > dp(ctx, 8)) {
                    dockDragged = true
                    if (!voiceStarted) mainHandler.removeCallbacks(startVoice)
                }
                if (!dockDragged) return true
                if (voiceStarted) { updateVoicePanel(event.rawX, event.rawY); return true }
                params.x = (state[2] + event.rawX - state[0]).toInt(); params.y = (state[3] + event.rawY - state[1]).toInt()
                runCatching { wm.updateViewLayout(view, params) }; return true
            }
            MotionEvent.ACTION_UP -> {
                lastTouchedAt = android.os.SystemClock.uptimeMillis()
                mainHandler.removeCallbacks(startVoice)
                if (voiceStarted) {
                    val duration = android.os.SystemClock.uptimeMillis() - pressedAt
                    finishVoice(event.rawX, event.rawY, duration)
                    dragStart = null
                    return true
                }
                if (!dockDragged) { onTap(); return true }
                dockSide = if (event.rawX < ctx.resources.displayMetrics.widthPixels / 2f) CapsuleDockSide.Left else CapsuleDockSide.Right
                params.x = if (dockSide == CapsuleDockSide.Left) dp(ctx, 8) else ctx.resources.displayMetrics.widthPixels - params.width - dp(ctx, 8)
                CapsuleSettings.setDock(ctx, dockSide, params.y.toFloat() / ctx.resources.displayMetrics.heightPixels)
                runCatching { wm.updateViewLayout(view, params) }; return true
            }
        }
        return true
    }

    private fun beginVoice() {
        val p = ports ?: return
        if (cardOpen || failureLatched || !CapsuleSettings.overlayAllowed(context ?: return) || voiceStarted) return
        pendingTap?.let(mainHandler::removeCallbacks); pendingTap = null
        voiceStarted = true
        voiceRelease = kotlinx.coroutines.CompletableDeferred()
        if (!showVoicePanel()) return
        mainHandler.postDelayed(voiceMaximum, CapsuleVoice.MAX_HOLD_MS)
        voiceJob = scope?.launch {
            try {
                val pcm = p.recordVoice { _ -> mainHandler.post { (voicePanel as? LinearLayout)?.findViewWithTag<TextView>("capsule-voice-status")?.text = "Listening…" } }
                pendingVoiceDrop = voiceRelease?.await() ?: CapsuleVoiceDrop.Cancel
                if (pendingVoiceDrop == CapsuleVoiceDrop.Cancel) { completeVoice(null, null); return@launch }
                val transcript = p.transcribeVoice(pcm) { _ -> mainHandler.post { (voicePanel as? LinearLayout)?.findViewWithTag<TextView>("capsule-voice-status")?.text = "Converting…" } }
                completeVoice(transcript, null)
            } catch (failure: Throwable) {
                if (failure is kotlinx.coroutines.CancellationException) throw failure
                val detail = failure.message.orEmpty()
                val problem = when {
                    detail.contains("permission", true) || detail.contains("microphone", true) -> VoiceProblem.NoPermission
                    detail.contains("speech", true) || detail.contains("audio recorded", true) -> VoiceProblem.NoMatch
                    else -> VoiceProblem.Unavailable
                }
                completeVoice(null, problem)
            }
        }
    }

    private fun showVoicePanel(): Boolean {
        val ctx = context ?: return false
        val wm = manager ?: return false
        val dim = View(ctx).apply { setBackgroundColor(0x66000000); isClickable = true }
        val dimParams = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT)
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 12))
            background = shape(0xf2212126.toInt(), 24)
            addView(TextView(ctx).apply { text = "Listening…"; textSize = 16f; setTextColor(-1); gravity = Gravity.CENTER; setTag("capsule-voice-status") })
            addView(TextView(ctx).apply { text = "Cancel                         Edit"; textSize = 14f; setTextColor(-1); gravity = Gravity.CENTER; setPadding(0, dp(ctx, 12), 0, 0); setTag("capsule-voice-targets") })
            contentDescription = "Listening. Release over Cancel to discard or Edit to review."
        }
        val panelParams = WindowManager.LayoutParams(dp(ctx, 260), dp(ctx, 104), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            val dock = dockParams
            val rightOfDock = dockSide == CapsuleDockSide.Left
            x = (if (rightOfDock) (dock?.x ?: dp(ctx, 8)) + (dock?.width ?: dp(ctx, 40)) + dp(ctx, 8)
                else (dock?.x ?: ctx.resources.displayMetrics.widthPixels - dp(ctx, 48)) - dp(ctx, 268))
                .coerceIn(0, (ctx.resources.displayMetrics.widthPixels - dp(ctx, 268)).coerceAtLeast(0))
            y = dock?.y ?: dp(ctx, 180)
        }
        return runCatching { wm.addView(dim, dimParams); wm.addView(panel, panelParams); voiceDim = dim; voicePanel = panel; true }
            .getOrElse { remove(dim); voiceStarted = false; voiceDim = null; voicePanel = null; flashNote("Voice input unavailable"); ports?.finishVoice(); false }
    }

    private fun updateVoicePanel(x: Float, y: Float) {
        val panel = voicePanel ?: return
        val loc = IntArray(2); panel.getLocationOnScreen(loc)
        val target = panel.findViewWithTag<TextView>("capsule-voice-targets") ?: return
        val slop = dp(context ?: return, CapsuleVoice.TARGET_SLOP_DP).toFloat()
        val cancel = CapsuleRect(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + panel.width / 2).toFloat(), (loc[1] + panel.height).toFloat())
        val edit = CapsuleRect((loc[0] + panel.width / 2).toFloat(), loc[1].toFloat(), (loc[0] + panel.width).toFloat(), (loc[1] + panel.height).toFloat())
        target.text = when (CapsuleVoice.drop(x, y, cancel, edit, slop)) {
            CapsuleVoiceDrop.Cancel -> "Release to cancel"
            CapsuleVoiceDrop.Edit -> "Release to edit"
            CapsuleVoiceDrop.Send -> "Release to send"
        }
    }

    private fun finishVoice(x: Float, y: Float, durationMs: Long, forcedDrop: CapsuleVoiceDrop? = null) {
        val p = ports ?: return
        if (!CapsuleVoice.shouldFinish(durationMs)) { p.finishVoice(); voiceJob?.cancel(); endVoice(); return }
        p.finishVoice()
        mainHandler.removeCallbacks(voiceMaximum)
        val panel = voicePanel
        val loc = IntArray(2); panel?.getLocationOnScreen(loc)
        val drop = forcedDrop ?: if (panel == null) CapsuleVoiceDrop.Cancel else {
            val cancel = CapsuleRect(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + panel.width / 2).toFloat(), (loc[1] + panel.height).toFloat())
            val edit = CapsuleRect((loc[0] + panel.width / 2).toFloat(), loc[1].toFloat(), (loc[0] + panel.width).toFloat(), (loc[1] + panel.height).toFloat())
            CapsuleVoice.drop(x, y, cancel, edit, dp(context ?: return, CapsuleVoice.TARGET_SLOP_DP).toFloat())
        }
        pendingVoiceDrop = drop
        voiceRelease?.complete(drop)
        voiceJob?.invokeOnCompletion { mainHandler.post { endVoice() } }
    }

    private var pendingVoiceDrop = CapsuleVoiceDrop.Send
    private fun completeVoice(transcript: String?, problem: VoiceProblem?) {
        val p = ports ?: return
        val run = CapsuleFaradayProjection.project(p.journal.value, System.currentTimeMillis()).map(MODEL::cardRunOf)
        val idle = if (run.isEmpty()) CapsuleIdleTarget(p.currentConversationId(), "Faraday", current = true) else null
        val card = CapsuleCards.of(run, idle = idle)
        val route = CapsuleVoice.route(pendingVoiceDrop, card?.input, transcript, problem)
        if (route.outcome == CapsuleVoiceOutcome.Submit && card?.run?.kind?.let { it in setOf(
                CapsuleKind.NeedTakeover, CapsuleKind.NeedConfirm, CapsuleKind.KeptPage, CapsuleKind.HandedOver) } == true) {
            expand()
            return
        }
        when (route.outcome) {
            CapsuleVoiceOutcome.Submit -> {
                val target = card?.conversationId
                val result = CapsuleFaradayProjection.routeInput(route.input ?: CapsuleInputKind.Start, p.busy.value,
                    target == p.currentConversationId()).let { decision -> when (decision) {
                    CapsuleFaradayProjection.InputDecision.SendCurrent -> p.sendCurrent(transcript.orEmpty(), null)
                    CapsuleFaradayProjection.InputDecision.SendTargeted -> p.sendTargeted(target.orEmpty(), transcript.orEmpty(), null)
                    CapsuleFaradayProjection.InputDecision.Steer -> p.steer(target.orEmpty(), card?.run?.run?.key, transcript.orEmpty())
                    is CapsuleFaradayProjection.InputDecision.Busy -> decision.message
                    is CapsuleFaradayProjection.InputDecision.Error -> decision.message
                    CapsuleFaradayProjection.InputDecision.SelectThenSend -> "This conversation is not ready for a message."
                } }
                flashNote(result ?: CapsuleVoice.sent(transcript.orEmpty()))
            }
            CapsuleVoiceOutcome.OpenDraft -> {
                expand()
                cardWindow?.let { root ->
                    root.findViewWithTag<EditText>("capsule-field")?.let { field ->
                        field.setText(transcript.orEmpty()); field.setSelection(field.text.length); field.requestFocus(); setCardFocusable(true)
                        (context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                            ?.showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            }
            CapsuleVoiceOutcome.NoMatch, CapsuleVoiceOutcome.OpenFaraday, CapsuleVoiceOutcome.Error -> flashNote(route.note ?: "Voice input unavailable")
            CapsuleVoiceOutcome.Discard -> Unit
        }
    }

    private fun endVoice() {
        mainHandler.removeCallbacks(voiceMaximum)
        remove(voicePanel); remove(voiceDim); voicePanel = null; voiceDim = null; voiceStarted = false
        refresh()
    }

    private fun flashScreenshot() {
        val dock = dockWindow ?: return
        dock.animate().cancel()
        dock.animate().alpha(0.2f).setDuration(80).withEndAction {
            dock.animate().alpha(1f).setDuration(240).start()
        }.start()
    }

    private fun swapDockSide() {
        val ctx = context ?: return
        val params = dockParams ?: return
        dockSide = if (dockSide == CapsuleDockSide.Left) CapsuleDockSide.Right else CapsuleDockSide.Left
        params.x = if (dockSide == CapsuleDockSide.Left) dp(ctx, 8) else ctx.resources.displayMetrics.widthPixels - params.width - dp(ctx, 8)
        CapsuleSettings.setDock(ctx, dockSide, params.y.toFloat() / ctx.resources.displayMetrics.heightPixels)
        runCatching { dockWindow?.let { manager?.updateViewLayout(it, params) } }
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
        mainHandler.removeCallbacks(startVoice); mainHandler.removeCallbacks(voiceMaximum); mainHandler.removeCallbacks(fadeRefresh)
        ports?.finishVoice(); voiceJob?.cancel(); voiceJob = null; voiceStarted = false
        remove(voicePanel); voicePanel = null; remove(voiceDim); voiceDim = null
        noteJob?.cancel(); noteJob = null; noteWindow?.let(::remove); noteWindow = null
        remove(cardWindow); cardWindow = null; remove(dockWindow); dockWindow = null
        remove(handedOverWindow); handedOverWindow = null; manager = null; cardOpen = false
        cardParams = null; dockParams = null; displayedView = null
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
