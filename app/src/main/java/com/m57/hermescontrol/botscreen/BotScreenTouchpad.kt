package com.m57.hermescontrol.botscreen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.m57.hermescontrol.R
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.hypot

internal enum class TouchpadButton(
    val mask: Int,
) {
    LEFT(0x1),
    RIGHT(0x4),
}

internal enum class RemoteSpecialKey(
    val jsName: String,
) {
    ESCAPE("Escape"),
    TAB("Tab"),
    BACKSPACE("Backspace"),
    ENTER("Enter"),
    ARROW_LEFT("ArrowLeft"),
    ARROW_UP("ArrowUp"),
    ARROW_DOWN("ArrowDown"),
    ARROW_RIGHT("ArrowRight"),
}

internal interface BotScreenController {
    fun movePointerBy(
        dx: Float,
        dy: Float,
    )

    fun clickPointer(button: TouchpadButton)

    fun setPointerButton(
        button: TouchpadButton,
        down: Boolean,
    )

    fun scrollPointer(
        dxSteps: Int,
        dySteps: Int,
    )

    fun sendText(text: String)

    fun sendCtrlCharacter(char: Char)

    fun sendSpecialKey(
        key: RemoteSpecialKey,
        ctrl: Boolean = false,
    )
}

internal data class TouchPointer(
    val id: Long,
    val xDp: Float,
    val yDp: Float,
)

internal object TouchpadMath {
    private const val SLOW_SPEED_DP_PER_SEC = 80f
    private const val FAST_SPEED_DP_PER_SEC = 600f
    private const val MIN_GAIN = 1.25f
    private const val MAX_GAIN = 3.8f

    fun acceleratedDelta(
        dxDp: Float,
        dyDp: Float,
        dtMillis: Long,
    ): Pair<Float, Float> {
        val distanceDp = hypot(dxDp, dyDp)
        if (distanceDp == 0f) return 0f to 0f
        val clampedDt = dtMillis.coerceIn(4L, 100L)
        val speed = distanceDp * 1000f / clampedDt
        val span = FAST_SPEED_DP_PER_SEC - SLOW_SPEED_DP_PER_SEC
        val fraction = ((speed - SLOW_SPEED_DP_PER_SEC) / span).coerceIn(0f, 1f)
        val smooth = fraction * fraction * (3f - 2f * fraction)
        val gain = MIN_GAIN + (MAX_GAIN - MIN_GAIN) * smooth
        return (dxDp * gain) to (dyDp * gain)
    }

    fun consumeScrollSteps(
        accumulatedDp: Float,
        stepDp: Float = 18f,
    ): Pair<Int, Float> {
        if (stepDp <= 0f) return 0 to accumulatedDp
        val steps = (accumulatedDp / stepDp).toInt()
        val remainder = accumulatedDp - steps * stepDp
        return steps to remainder
    }
}

/** Recognizes laptop-style touchpad gestures from active touch points in dp coordinates. */
internal class TouchpadGestureTracker(
    private val onMove: (Float, Float) -> Unit,
    private val onClick: (TouchpadButton) -> Unit,
    private val onButtonChanged: (TouchpadButton, Boolean) -> Unit,
    private val onScroll: (Int, Int) -> Unit,
    private val onDraggingChanged: (Boolean) -> Unit = {},
) {
    private enum class Mode {
        IDLE,
        ONE_DOWN,
        DRAGGING,
        TWO_DOWN,
        TWO_TAP_PENDING_LIFT,
        TWO_SCROLL,
        WAIT_ALL_UP,
    }

    private var mode = Mode.IDLE
    private var primaryId = -1L

    private var downAtMs = 0L
    private var lastEventMs = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var movedBeyondTap = false
    private var cursorMoving = false
    private var armedDrag = false

    private var lastLeftTapAtMs = Long.MIN_VALUE / 4
    private var lastLeftTapX = 0f
    private var lastLeftTapY = 0f

    private var twoDownAtMs = 0L
    private var twoFirstId = -1L
    private var twoFirstStartX = 0f
    private var twoFirstStartY = 0f
    private var twoSecondId = -1L
    private var twoSecondStartX = 0f
    private var twoSecondStartY = 0f
    private var twoStartCx = 0f
    private var twoStartCy = 0f
    private var twoLastCx = 0f
    private var twoLastCy = 0f
    private var twoMovedBeyondTap = false
    private var scrollAccumX = 0f
    private var scrollAccumY = 0f
    private var draggingActive = false

    fun update(
        pointers: List<TouchPointer>,
        timeMs: Long,
    ) {
        when (mode) {
            Mode.IDLE -> handleIdle(pointers, timeMs)
            Mode.ONE_DOWN -> handleOneDown(pointers, timeMs)
            Mode.DRAGGING -> handleDragging(pointers, timeMs)
            Mode.TWO_DOWN -> handleTwoDown(pointers, timeMs)
            Mode.TWO_TAP_PENDING_LIFT -> handleTwoTapPendingLift(pointers, timeMs)
            Mode.TWO_SCROLL -> handleTwoScroll(pointers)
            Mode.WAIT_ALL_UP -> if (pointers.isEmpty()) resetToIdle()
        }
        lastEventMs = timeMs
    }

    fun cancel() {
        if (draggingActive) {
            draggingActive = false
            onDraggingChanged(false)
            onButtonChanged(TouchpadButton.LEFT, false)
        }
        resetToIdle()
    }

    private fun handleIdle(
        pointers: List<TouchPointer>,
        timeMs: Long,
    ) {
        when {
            pointers.isEmpty() -> Unit
            pointers.size == 1 -> startOneDown(pointers[0], timeMs)
            pointers.size == 2 -> startTwoDown(pointers[0], pointers[1], timeMs, timeMs)
            else -> mode = Mode.WAIT_ALL_UP
        }
    }

    private fun handleOneDown(
        pointers: List<TouchPointer>,
        timeMs: Long,
    ) {
        if (pointers.isEmpty()) {
            if (!movedBeyondTap && timeMs - downAtMs <= TAP_MAX_DURATION_MS) {
                onClick(TouchpadButton.LEFT)
                lastLeftTapAtMs = timeMs
                lastLeftTapX = lastX
                lastLeftTapY = lastY
            }
            resetToIdle()
            return
        }
        if (pointers.size > 2) {
            mode = Mode.WAIT_ALL_UP
            return
        }
        if (pointers.size == 2) {
            if (cursorMoving) {
                mode = Mode.WAIT_ALL_UP
                return
            }
            val first = pointers.firstOrNull { it.id == primaryId } ?: pointers[0]
            val second = pointers.first { it.id != first.id }
            startTwoDown(first, second, downAtMs, timeMs)
            return
        }

        val current = pointers[0]
        if (current.id != primaryId) {
            startOneDown(current, timeMs)
            return
        }

        val totalDist = hypot(current.xDp - downX, current.yDp - downY)
        if (totalDist >= TAP_MAX_MOVE_DP) {
            movedBeyondTap = true
        }

        val dx = current.xDp - lastX
        val dy = current.yDp - lastY
        lastX = current.xDp
        lastY = current.yDp

        if (armedDrag && totalDist >= DRAG_START_MOVE_DP) {
            armedDrag = false
            mode = Mode.DRAGGING
            draggingActive = true
            cursorMoving = true
            movedBeyondTap = true
            onButtonChanged(TouchpadButton.LEFT, true)
            onDraggingChanged(true)
            emitAcceleratedMove(current.xDp - downX, current.yDp - downY, timeMs - downAtMs)
            return
        }

        if (!cursorMoving && totalDist >= MOVE_DEADZONE_DP && !armedDrag) {
            cursorMoving = true
            emitAcceleratedMove(current.xDp - downX, current.yDp - downY, timeMs - downAtMs)
        } else if (cursorMoving) {
            emitAcceleratedMove(dx, dy, timeMs - lastEventMs)
        }
    }

    private fun handleDragging(
        pointers: List<TouchPointer>,
        timeMs: Long,
    ) {
        val current = pointers.firstOrNull { it.id == primaryId }
        if (current == null) {
            draggingActive = false
            onDraggingChanged(false)
            onButtonChanged(TouchpadButton.LEFT, false)
            if (pointers.isEmpty()) resetToIdle() else mode = Mode.WAIT_ALL_UP
            return
        }
        val dx = current.xDp - lastX
        val dy = current.yDp - lastY
        lastX = current.xDp
        lastY = current.yDp
        emitAcceleratedMove(dx, dy, timeMs - lastEventMs)
    }

    private fun handleTwoDown(
        pointers: List<TouchPointer>,
        timeMs: Long,
    ) {
        if (pointers.size > 2) {
            mode = Mode.WAIT_ALL_UP
            return
        }
        if (pointers.isEmpty()) {
            if (!twoMovedBeyondTap && timeMs - twoDownAtMs <= TWO_TAP_MAX_DURATION_MS) {
                onClick(TouchpadButton.RIGHT)
            }
            resetToIdle()
            return
        }
        if (pointers.size == 1) {
            val remaining = pointers[0]
            val remainingStart = twoStartFor(remaining.id)
            val movedSinceStart =
                remainingStart?.let { (sx, sy) -> hypot(remaining.xDp - sx, remaining.yDp - sy) } ?: Float.MAX_VALUE
            val withinTap =
                !twoMovedBeyondTap &&
                    movedSinceStart < TWO_TAP_MAX_MOVE_DP &&
                    timeMs - twoDownAtMs <= TWO_TAP_MAX_DURATION_MS
            if (withinTap && remainingStart != null) {
                primaryId = remaining.id
                downX = remainingStart.first
                downY = remainingStart.second
                lastX = remaining.xDp
                lastY = remaining.yDp
                mode = Mode.TWO_TAP_PENDING_LIFT
            } else {
                mode = Mode.WAIT_ALL_UP
            }
            return
        }

        val p1 = pointers[0]
        val p2 = pointers[1]
        val cx = (p1.xDp + p2.xDp) * 0.5f
        val cy = (p1.yDp + p2.yDp) * 0.5f
        val totalCentroidDist = hypot(cx - twoStartCx, cy - twoStartCy)
        if (totalCentroidDist >= TWO_TAP_MAX_MOVE_DP || pointerMovedBeyondTwoTap(p1) || pointerMovedBeyondTwoTap(p2)) {
            twoMovedBeyondTap = true
        }
        if (totalCentroidDist >= TWO_SCROLL_DEADZONE_DP) {
            mode = Mode.TWO_SCROLL
            scrollAccumX = -(cx - twoStartCx)
            scrollAccumY = -(cy - twoStartCy)
            twoLastCx = cx
            twoLastCy = cy
            flushScrollSteps()
            return
        }
        twoLastCx = cx
        twoLastCy = cy
    }

    private fun handleTwoTapPendingLift(
        pointers: List<TouchPointer>,
        timeMs: Long,
    ) {
        if (pointers.isEmpty()) {
            if (!twoMovedBeyondTap && timeMs - twoDownAtMs <= TWO_TAP_MAX_DURATION_MS) {
                onClick(TouchpadButton.RIGHT)
            }
            resetToIdle()
            return
        }
        if (pointers.size > 1 || pointers[0].id != primaryId) {
            mode = Mode.WAIT_ALL_UP
            return
        }
        val remaining = pointers[0]
        if (hypot(remaining.xDp - downX, remaining.yDp - downY) >= TWO_TAP_MAX_MOVE_DP ||
            timeMs - twoDownAtMs > TWO_TAP_MAX_DURATION_MS
        ) {
            mode = Mode.WAIT_ALL_UP
        }
    }

    private fun handleTwoScroll(pointers: List<TouchPointer>) {
        if (pointers.size != 2) {
            scrollAccumX = 0f
            scrollAccumY = 0f
            if (pointers.isEmpty()) resetToIdle() else mode = Mode.WAIT_ALL_UP
            return
        }
        val cx = (pointers[0].xDp + pointers[1].xDp) * 0.5f
        val cy = (pointers[0].yDp + pointers[1].yDp) * 0.5f
        val dcx = cx - twoLastCx
        val dcy = cy - twoLastCy
        twoLastCx = cx
        twoLastCy = cy
        scrollAccumX += -dcx
        scrollAccumY += -dcy
        flushScrollSteps()
    }

    private fun flushScrollSteps() {
        val (sx, remX) = TouchpadMath.consumeScrollSteps(scrollAccumX)
        val (sy, remY) = TouchpadMath.consumeScrollSteps(scrollAccumY)
        scrollAccumX = remX
        scrollAccumY = remY
        if (sx != 0 || sy != 0) {
            onScroll(sx, sy)
        }
    }

    private fun emitAcceleratedMove(
        dxDp: Float,
        dyDp: Float,
        dtMs: Long,
    ) {
        val (adx, ady) = TouchpadMath.acceleratedDelta(dxDp, dyDp, dtMs)
        if (adx != 0f || ady != 0f) {
            onMove(adx, ady)
        }
    }

    private fun startOneDown(
        pointer: TouchPointer,
        timeMs: Long,
    ) {
        mode = Mode.ONE_DOWN
        primaryId = pointer.id
        downAtMs = timeMs
        lastEventMs = timeMs
        downX = pointer.xDp
        downY = pointer.yDp
        lastX = pointer.xDp
        lastY = pointer.yDp
        movedBeyondTap = false
        cursorMoving = false
        armedDrag =
            (timeMs - lastLeftTapAtMs) in 0L..DOUBLE_TAP_WINDOW_MS &&
            hypot(pointer.xDp - lastLeftTapX, pointer.yDp - lastLeftTapY) <= DOUBLE_TAP_MAX_DISTANCE_DP
    }

    private fun startTwoDown(
        first: TouchPointer,
        second: TouchPointer,
        startMs: Long,
        nowMs: Long,
    ) {
        mode = Mode.TWO_DOWN
        primaryId = first.id
        twoFirstId = first.id
        twoFirstStartX = first.xDp
        twoFirstStartY = first.yDp
        twoSecondId = second.id
        twoSecondStartX = second.xDp
        twoSecondStartY = second.yDp
        downX = first.xDp
        downY = first.yDp
        twoDownAtMs = startMs
        lastEventMs = nowMs
        twoStartCx = (first.xDp + second.xDp) * 0.5f
        twoStartCy = (first.yDp + second.yDp) * 0.5f
        twoLastCx = twoStartCx
        twoLastCy = twoStartCy
        twoMovedBeyondTap = false
        scrollAccumX = 0f
        scrollAccumY = 0f
        armedDrag = false
        cursorMoving = false
    }

    private fun twoStartFor(id: Long): Pair<Float, Float>? =
        when (id) {
            twoFirstId -> twoFirstStartX to twoFirstStartY
            twoSecondId -> twoSecondStartX to twoSecondStartY
            else -> null
        }

    private fun pointerMovedBeyondTwoTap(pointer: TouchPointer): Boolean {
        val start = twoStartFor(pointer.id) ?: return true
        return hypot(pointer.xDp - start.first, pointer.yDp - start.second) >= TWO_TAP_MAX_MOVE_DP
    }

    private fun resetToIdle() {
        mode = Mode.IDLE
        primaryId = -1L
        twoFirstId = -1L
        twoSecondId = -1L
        movedBeyondTap = false
        cursorMoving = false
        armedDrag = false
        twoMovedBeyondTap = false
        scrollAccumX = 0f
        scrollAccumY = 0f
    }

    private companion object {
        const val MOVE_DEADZONE_DP = 4f
        const val TAP_MAX_MOVE_DP = 8f
        const val TWO_TAP_MAX_MOVE_DP = 12f
        const val TAP_MAX_DURATION_MS = 260L
        const val TWO_TAP_MAX_DURATION_MS = 300L
        const val DOUBLE_TAP_WINDOW_MS = 260L
        const val DOUBLE_TAP_MAX_DISTANCE_DP = 24f
        const val DRAG_START_MOVE_DP = 6f
        const val TWO_SCROLL_DEADZONE_DP = 8f
    }
}

@Composable
internal fun BotScreenTouchpad(
    enabled: Boolean,
    controller: BotScreenController?,
    modifier: Modifier = Modifier,
) {
    val activeController by rememberUpdatedState(controller)
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    var tapDragging by remember { mutableStateOf(false) }
    var leftHeld by remember { mutableStateOf(false) }
    var rightHeld by remember { mutableStateOf(false) }

    val tracker =
        remember {
            TouchpadGestureTracker(
                onMove = { dx, dy -> activeController?.movePointerBy(dx, dy) },
                onClick = { button ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    activeController?.clickPointer(button)
                },
                onButtonChanged = { button, down ->
                    activeController?.setPointerButton(button, down)
                },
                onScroll = { dxSteps, dySteps -> activeController?.scrollPointer(dxSteps, dySteps) },
                onDraggingChanged = { dragging ->
                    tapDragging = dragging
                    if (dragging) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
            )
        }

    DisposableEffect(enabled, activeController) {
        onDispose {
            tracker.cancel()
            tapDragging = false
            if (leftHeld) {
                leftHeld = false
                activeController?.setPointerButton(TouchpadButton.LEFT, false)
            }
            if (rightHeld) {
                rightHeld = false
                activeController?.setPointerButton(TouchpadButton.RIGHT, false)
            }
        }
    }

    val containerColor =
        if (enabled) MaterialTheme.colorScheme.surfaceContainer else MaterialTheme.colorScheme.surfaceContainerLow
    val contentColor =
        if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val touchpadLabel = stringResource(R.string.bot_screen_touchpad_label)
    val lockedLabel = stringResource(R.string.bot_screen_touchpad_locked)
    val hintLabel = stringResource(R.string.bot_screen_touchpad_hint)
    val draggingLabel = stringResource(R.string.bot_screen_touchpad_dragging)
    val isDragging = tapDragging || leftHeld

    Surface(
        modifier =
            modifier
                .testTag("bot_screen_touchpad")
                .semantics {
                    contentDescription = touchpadLabel
                    if (!enabled) stateDescription = lockedLabel
                },
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight()) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("bot_screen_touchpad_surface")
                        .then(
                            if (enabled && controller != null) {
                                Modifier.pointerInput(enabled, controller) {
                                    awaitEachGesture {
                                        try {
                                            val first = awaitFirstDown(requireUnconsumed = false)
                                            first.consume()
                                            var lastTimeMs = first.uptimeMillis
                                            val firstXDp = with(density) { first.position.x.toDp() }.value
                                            val firstYDp = with(density) { first.position.y.toDp() }.value
                                            tracker.update(
                                                listOf(
                                                    TouchPointer(
                                                        id = first.id.value,
                                                        xDp = firstXDp,
                                                        yDp = firstYDp,
                                                    ),
                                                ),
                                                lastTimeMs,
                                            )
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val timeMs = event.changes.firstOrNull()?.uptimeMillis ?: lastTimeMs
                                                lastTimeMs = timeMs
                                                val pressed =
                                                    event.changes
                                                        .filter { it.pressed }
                                                        .map { change ->
                                                            change.consume()
                                                            val xDp =
                                                                with(density) { change.position.x.toDp() }.value
                                                            val yDp =
                                                                with(density) { change.position.y.toDp() }.value
                                                            TouchPointer(
                                                                id = change.id.value,
                                                                xDp = xDp,
                                                                yDp = yDp,
                                                            )
                                                        }
                                                event.changes.forEach { it.consume() }
                                                tracker.update(pressed, timeMs)
                                                if (pressed.isEmpty()) break
                                            }
                                        } catch (cancel: CancellationException) {
                                            tracker.cancel()
                                            throw cancel
                                        }
                                    }
                                }
                            } else {
                                Modifier
                            },
                        ).padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                if (!enabled) {
                    Text(
                        text = lockedLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    val hintColor =
                        if (isDragging) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    Text(
                        text = if (isDragging) draggingLabel else hintLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = hintColor,
                        modifier = Modifier.align(Alignment.BottomCenter),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TouchpadMouseButton(
                    label = stringResource(R.string.bot_screen_touchpad_left_click),
                    enabled = enabled && controller != null,
                    pressed = leftHeld,
                    testTag = "bot_screen_touchpad_left",
                    onPressedChanged = { down ->
                        leftHeld = down
                        if (down) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeController?.setPointerButton(TouchpadButton.LEFT, down)
                    },
                    onAccessibleClick = { activeController?.clickPointer(TouchpadButton.LEFT) },
                    modifier = Modifier.weight(1f),
                )
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TouchpadMouseButton(
                    label = stringResource(R.string.bot_screen_touchpad_right_click),
                    enabled = enabled && controller != null,
                    pressed = rightHeld,
                    testTag = "bot_screen_touchpad_right",
                    onPressedChanged = { down ->
                        rightHeld = down
                        if (down) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        activeController?.setPointerButton(TouchpadButton.RIGHT, down)
                    },
                    onAccessibleClick = { activeController?.clickPointer(TouchpadButton.RIGHT) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TouchpadMouseButton(
    label: String,
    enabled: Boolean,
    pressed: Boolean,
    testTag: String,
    onPressedChanged: (Boolean) -> Unit,
    onAccessibleClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestPressedChanged by rememberUpdatedState(onPressedChanged)
    val latestAccessibleClick by rememberUpdatedState(onAccessibleClick)
    val bgColor =
        when {
            !enabled -> MaterialTheme.colorScheme.surfaceContainerLow
            pressed -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainer
        }
    val textColor =
        when {
            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            pressed -> MaterialTheme.colorScheme.onSecondaryContainer
            else -> MaterialTheme.colorScheme.onSurface
        }
    Box(
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .background(bgColor)
                .testTag(testTag)
                .semantics {
                    role = Role.Button
                    contentDescription = label
                    if (enabled) {
                        onClick(label = label) {
                            latestAccessibleClick()
                            true
                        }
                    }
                }.then(
                    if (enabled) {
                        Modifier.pointerInput(enabled) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                latestPressedChanged(true)
                                try {
                                    waitForUpOrCancellation()
                                } finally {
                                    latestPressedChanged(false)
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                ).padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun BotScreenKeyboardBar(
    ctrlArmed: Boolean,
    onToggleCtrl: () -> Unit,
    onSpecialKey: (RemoteSpecialKey) -> Unit,
    onSwitchToTouchpad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .testTag("bot_screen_keyboard_bar"),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KeyboardBarKey(
                    label = stringResource(R.string.bot_screen_key_esc),
                    onClick = { onSpecialKey(RemoteSpecialKey.ESCAPE) },
                    testTag = "bot_screen_key_esc",
                )
                KeyboardBarKey(
                    label = stringResource(R.string.bot_screen_key_tab),
                    onClick = { onSpecialKey(RemoteSpecialKey.TAB) },
                    testTag = "bot_screen_key_tab",
                )
                KeyboardBarKey(
                    label = stringResource(R.string.bot_screen_key_ctrl),
                    selected = ctrlArmed,
                    onClick = onToggleCtrl,
                    testTag = "bot_screen_key_ctrl",
                )
                KeyboardBarKey(
                    label = "⌫",
                    accessibilityLabel = stringResource(R.string.bot_screen_key_backspace),
                    onClick = { onSpecialKey(RemoteSpecialKey.BACKSPACE) },
                    testTag = "bot_screen_key_backspace",
                )
                KeyboardBarKey(
                    label = "⏎",
                    accessibilityLabel = stringResource(R.string.bot_screen_key_enter),
                    onClick = { onSpecialKey(RemoteSpecialKey.ENTER) },
                    testTag = "bot_screen_key_enter",
                )
                KeyboardBarKey(
                    label = "←",
                    accessibilityLabel = stringResource(R.string.bot_screen_key_left),
                    onClick = { onSpecialKey(RemoteSpecialKey.ARROW_LEFT) },
                    testTag = "bot_screen_key_left",
                )
                KeyboardBarKey(
                    label = "↑",
                    accessibilityLabel = stringResource(R.string.bot_screen_key_up),
                    onClick = { onSpecialKey(RemoteSpecialKey.ARROW_UP) },
                    testTag = "bot_screen_key_up",
                )
                KeyboardBarKey(
                    label = "↓",
                    accessibilityLabel = stringResource(R.string.bot_screen_key_down),
                    onClick = { onSpecialKey(RemoteSpecialKey.ARROW_DOWN) },
                    testTag = "bot_screen_key_down",
                )
                KeyboardBarKey(
                    label = "→",
                    accessibilityLabel = stringResource(R.string.bot_screen_key_right),
                    onClick = { onSpecialKey(RemoteSpecialKey.ARROW_RIGHT) },
                    testTag = "bot_screen_key_right",
                )
            }
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TextButton(
                onClick = onSwitchToTouchpad,
                modifier = Modifier.heightIn(min = 48.dp).testTag("bot_screen_keyboard_to_touchpad"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardHide,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.bot_screen_touchpad_switch))
            }
        }
    }
}

@Composable
private fun KeyboardBarKey(
    label: String,
    onClick: () -> Unit,
    testTag: String,
    selected: Boolean? = null,
    accessibilityLabel: String = label,
) {
    val backgroundColor =
        if (selected == true) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        }
    val textColor =
        if (selected == true) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    Surface(
        modifier =
            Modifier
                .widthIn(min = 44.dp)
                .heightIn(min = 48.dp)
                .testTag(testTag)
                .clickable(onClick = onClick)
                .semantics {
                    role = Role.Button
                    contentDescription = accessibilityLabel
                    if (selected != null) {
                        this.selected = selected
                    }
                },
        shape = MaterialTheme.shapes.small,
        color = backgroundColor,
        contentColor = textColor,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun BotScreenKeyboardDock(
    draft: TextFieldValue,
    ctrlArmed: Boolean,
    onDraftChanged: (TextFieldValue) -> Unit,
    onToggleCtrl: () -> Unit,
    onSendText: (String) -> Unit,
    onCtrlCharacter: (Char) -> Unit,
    onSpecialKey: (RemoteSpecialKey) -> Unit,
    onSwitchToTouchpad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val placeholder = stringResource(R.string.bot_screen_input_placeholder)
    val sendLabel = stringResource(R.string.bot_screen_input_send)

    LaunchedEffect(Unit) {
        withFrameNanos { }
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        BotScreenKeyboardBar(
            ctrlArmed = ctrlArmed,
            onToggleCtrl = onToggleCtrl,
            onSpecialKey = onSpecialKey,
            onSwitchToTouchpad = {
                keyboardController?.hide()
                onSwitchToTouchpad()
            },
        )
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = { next ->
                        val prevText = draft.text
                        val nextText = next.text
                        if (ctrlArmed && prevText.isEmpty() && nextText.length == 1 && nextText[0] in '!'..'~') {
                            onCtrlCharacter(nextText[0])
                            onDraftChanged(TextFieldValue(""))
                        } else {
                            onDraftChanged(next)
                        }
                    },
                    modifier =
                        Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown || draft.text.isNotEmpty()) {
                                    return@onPreviewKeyEvent false
                                }
                                when (event.key) {
                                    Key.Backspace -> {
                                        onSpecialKey(RemoteSpecialKey.BACKSPACE)
                                        true
                                    }

                                    Key.Enter, Key.NumPadEnter -> {
                                        onSpecialKey(RemoteSpecialKey.ENTER)
                                        true
                                    }

                                    else -> {
                                        false
                                    }
                                }
                            }.testTag("bot_screen_text_input"),
                    singleLine = true,
                    textStyle =
                        MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Send,
                        ),
                    keyboardActions =
                        KeyboardActions(
                            onSend = {
                                if (draft.text.isNotEmpty()) {
                                    onSendText(draft.text)
                                    onDraftChanged(TextFieldValue(""))
                                } else {
                                    onSpecialKey(RemoteSpecialKey.ENTER)
                                }
                            },
                        ),
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (draft.text.isEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                IconButton(
                    onClick = {
                        if (draft.text.isNotEmpty()) {
                            onSendText(draft.text)
                            onDraftChanged(TextFieldValue(""))
                        } else {
                            onSpecialKey(RemoteSpecialKey.ENTER)
                        }
                    },
                    modifier = Modifier.testTag("bot_screen_text_send"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = sendLabel,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
