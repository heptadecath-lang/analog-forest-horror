package dev.analogforest

import android.content.Context
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import kotlin.math.min

/** Invisible controls: left side = floating move stick, right side = look drag. */
class GameView(ctx: Context, private val game: Game) : GLSurfaceView(ctx) {
    private var movePid = -1
    private var mx0 = 0f
    private var my0 = 0f
    private var lookPid = -1
    private var lx = 0f
    private var ly = 0f
    private var lookDownMs = 0L
    private var lookMoved = 0f

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(ForestRenderer(ctx, game))
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val radius = 0.11f * min(width, height)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val id = e.getPointerId(i)
                val x = e.getX(i)
                val y = e.getY(i)
                if (x < width * 0.45f) {
                    if (movePid == -1) { movePid = id; mx0 = x; my0 = y }
                } else if (lookPid == -1) {
                    lookPid = id; lx = x; ly = y; lookDownMs = e.eventTime; lookMoved = 0f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val id = e.getPointerId(i)
                    val x = e.getX(i)
                    val y = e.getY(i)
                    if (id == movePid) {
                        game.moveX = ((x - mx0) / radius).coerceIn(-1f, 1f)
                        game.moveY = (-(y - my0) / radius).coerceIn(-1f, 1f)
                    } else if (id == lookPid) {
                        lookMoved += kotlin.math.abs(x - lx) + kotlin.math.abs(y - ly)
                        game.addLook((x - lx) * 0.0035f, -(y - ly) * 0.0035f)
                        lx = x; ly = y
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val i = e.actionIndex
                val id = e.getPointerId(i)
                if (id == movePid) { movePid = -1; game.moveX = 0f; game.moveY = 0f }
                if (id == lookPid) {
                    // quick tap on the right side = detonate nearest vehicle ahead
                    if (e.eventTime - lookDownMs < 260 && lookMoved < 24f) game.requestTrigger()
                    lookPid = -1
                }

                if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
                    movePid = -1; lookPid = -1; game.moveX = 0f; game.moveY = 0f
                }
            }
        }
        return true
    }
}
