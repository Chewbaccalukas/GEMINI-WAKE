package com.example.game.world3d

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES32
import android.util.Log
import android.view.Surface
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Hardware-accelerated OpenGL ES 3.2 + EGL14 `TextureView` renderer for the Infinite Adventure 3D Viewport.
 *
 * Capabilities on Samsung Galaxy Note 20 5G (`SM-N981U` / Adreno 650):
 * 1. **Zero-Copy Video Texture Skybox & Portals**: Allocates dual `GL_TEXTURE_EXTERNAL_OES` textures
 *    (`samplerExternalOES`) bound to `SurfaceTexture` -> `Surface` targets so `Media3 ExoPlayer`
 *    streams decoded H.264/HEVC video frames directly onto the GPU skybox dome with smooth shader cross-fades.
 * 2. **Simplex Procedural Terrain + 3D Loot Beacons**: Renders lit triangle meshes with directional sun
 *    azimuth/elevation shading and water reflections.
 * 3. **Adaptive 30 / 60 / 120 FPS Frame Pacing**: Enforces the user's selected [RenderFpsCap] without UI jank.
 */
class AdventureGlRenderer(
    private val onVideoSurfaceReady: (primarySurface: Surface, secondarySurface: Surface) -> Unit = { _, _ -> },
    private val onVideoSurfaceDestroyed: () -> Unit = {},
    private val onSplineTickProgress: (Float) -> Unit = {}
) : TextureView.SurfaceTextureListener {

    private val stateRef = AtomicReference(AdventureWorld3DState())
    private val running = AtomicBoolean(false)
    private val meshDirty = AtomicBoolean(true)
    private val primaryVideoFrameAvailable = AtomicBoolean(false)
    private val secondaryVideoFrameAvailable = AtomicBoolean(false)

    @Volatile
    private var viewportWidth: Int = 1

    @Volatile
    private var viewportHeight: Int = 1

    @Volatile
    private var crossFadeTargetSlot: Int = 0 // 0 = primary OES, 1 = secondary OES

    @Volatile
    private var hasActiveVideoStream: Boolean = false

    @Volatile
    var currentCrossFadeAlpha: Float = 0f
        private set

    @Volatile
    var lastComputedPose: ComputedCameraPose? = null
        private set

    private var renderThread: Thread? = null
    private var activeLoopRunningFlag: AtomicBoolean? = null
    private var activeLoopReleaseOutputSurfaceFlag: AtomicBoolean? = null

    fun updateWorldState(newState: AdventureWorld3DState, rebuildMesh: Boolean = false) {
        val prev = stateRef.getAndSet(newState)
        if (rebuildMesh ||
            prev.terrainConfig != newState.terrainConfig ||
            prev.placedObjects != newState.placedObjects ||
            prev.lootBeacons != newState.lootBeacons ||
            prev.sculptHeightOffsets != newState.sculptHeightOffsets
        ) {
            meshDirty.set(true)
        }
        hasActiveVideoStream = !newState.activeVideoPath.isNullOrBlank()
    }

    fun triggerVideoSlotCrossFade(targetSlot: Int) {
        crossFadeTargetSlot = targetSlot.coerceIn(0, 1)
        hasActiveVideoStream = true
    }

    /**
     * Pure deterministic cross-fade alpha stepper (also callable from JVM unit tests).
     */
    fun stepCrossFadeAlpha(current: Float, targetSlot: Int, dtSec: Float): Float {
        val target = if (targetSlot == 1) 1f else 0f
        val speed = 1.8f * dtSec.coerceIn(0f, 0.25f)
        return when {
            current < target -> (current + speed).coerceAtMost(target)
            current > target -> (current - speed).coerceAtLeast(target)
            else -> current
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        viewportWidth = max(1, width)
        viewportHeight = max(1, height)
        startRenderLoop(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        viewportWidth = max(1, width)
        viewportHeight = max(1, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val releaseOnGlExit = activeLoopReleaseOutputSurfaceFlag
        val hadActiveThread = renderThread?.isAlive == true
        if (hadActiveThread && releaseOnGlExit != null) {
            // Defer SurfaceTexture.release() until the GL thread finishes eglDestroySurface/eglTerminate
            // so we never block the Android UI thread or SurfaceSyncGroup with a synchronous join.
            releaseOnGlExit.set(true)
            stopRenderLoop(awaitTerminationMs = 0L)
            return false
        }
        stopRenderLoop(awaitTerminationMs = 0L)
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun startRenderLoop(outputSurfaceTexture: SurfaceTexture) {
        stopRenderLoop(awaitTerminationMs = 0L)
        val loopRunning = AtomicBoolean(true)
        val releaseOutputOnExit = AtomicBoolean(false)
        running.set(true)
        meshDirty.set(true)
        activeLoopRunningFlag = loopRunning
        activeLoopReleaseOutputSurfaceFlag = releaseOutputOnExit
        renderThread = Thread(
            { runGlLoopSafely(outputSurfaceTexture, loopRunning, releaseOutputOnExit) },
            "Gemi-AdventureGL-Thread"
        ).apply {
            isDaemon = true
            start()
        }
    }

    fun stopRenderLoop(awaitTerminationMs: Long = 0L) {
        running.set(false)
        activeLoopRunningFlag?.set(false)
        activeLoopRunningFlag = null
        activeLoopReleaseOutputSurfaceFlag = null
        val thread = renderThread
        renderThread = null
        if (thread != null) {
            runCatching { thread.interrupt() }
            if (awaitTerminationMs > 0L && Thread.currentThread() !== thread) {
                runCatching { thread.join(awaitTerminationMs) }
            }
        }
    }

    private fun runGlLoopSafely(
        outputSurfaceTexture: SurfaceTexture,
        loopRunning: AtomicBoolean,
        releaseOutputSurfaceOnExit: AtomicBoolean
    ) {
        var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        var oesSurfaceTex0: SurfaceTexture? = null
        var oesSurfaceTex1: SurfaceTexture? = null
        var videoSurface0: Surface? = null
        var videoSurface1: Surface? = null

        try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) return
            val version = IntArray(2)
            if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) return

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
                return
            }
            val chosenConfig = configs[0] ?: return

            // Request OpenGL ES 3.2 first, fall back to ES 3.0 if needed
            val ctx32Attribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, 0x30FB, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(eglDisplay, chosenConfig, EGL14.EGL_NO_CONTEXT, ctx32Attribs, 0)
            if (eglContext == null || eglContext == EGL14.EGL_NO_CONTEXT) {
                val ctx30Attribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
                eglContext = EGL14.eglCreateContext(eglDisplay, chosenConfig, EGL14.EGL_NO_CONTEXT, ctx30Attribs, 0)
            }
            if (eglContext == null || eglContext == EGL14.EGL_NO_CONTEXT) return

            val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, chosenConfig, outputSurfaceTexture, surfaceAttribs, 0)
            if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) return
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) return

            // Compile GLES 3.2 shaders
            val terrainProgram = compileShaderProgram(TERRAIN_VERTEX_SHADER, TERRAIN_FRAGMENT_SHADER)
            val skyboxProgram = compileShaderProgram(SKYBOX_VERTEX_SHADER, SKYBOX_FRAGMENT_SHADER)

            // Allocate dual GL_TEXTURE_EXTERNAL_OES textures for zero-copy Media3 ExoPlayer video cross-fading
            val oesTexIds = IntArray(2)
            GLES32.glGenTextures(2, oesTexIds, 0)
            for (texId in oesTexIds) {
                GLES32.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
                GLES32.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES32.GL_TEXTURE_MIN_FILTER, GLES32.GL_LINEAR)
                GLES32.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES32.GL_TEXTURE_MAG_FILTER, GLES32.GL_LINEAR)
                GLES32.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES32.GL_TEXTURE_WRAP_S, GLES32.GL_CLAMP_TO_EDGE)
                GLES32.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES32.GL_TEXTURE_WRAP_T, GLES32.GL_CLAMP_TO_EDGE)
            }

            oesSurfaceTex0 = SurfaceTexture(oesTexIds[0]).apply {
                setDefaultBufferSize(1280, 720)
                setOnFrameAvailableListener { primaryVideoFrameAvailable.set(true) }
            }
            oesSurfaceTex1 = SurfaceTexture(oesTexIds[1]).apply {
                setDefaultBufferSize(1280, 720)
                setOnFrameAvailableListener { secondaryVideoFrameAvailable.set(true) }
            }
            videoSurface0 = Surface(oesSurfaceTex0)
            videoSurface1 = Surface(oesSurfaceTex1)
            runCatching { onVideoSurfaceReady(videoSurface0, videoSurface1) }

            val skyboxQuadBuffer = buildFullScreenQuadBuffer()
            var terrainVertexBuffer: FloatBuffer? = null
            var terrainVertexCount = 0

            GLES32.glEnable(GLES32.GL_DEPTH_TEST)
            var lastFrameNs = System.nanoTime()

            while (running.get() && loopRunning.get() && !Thread.currentThread().isInterrupted) {
                val frameStartMs = System.currentTimeMillis()
                val nowNs = System.nanoTime()
                val dtSec = ((nowNs - lastFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.1f)
                lastFrameNs = nowNs

                val snap = stateRef.get()
                if (meshDirty.compareAndSet(true, false) || terrainVertexBuffer == null) {
                    val mesh = SimplexTerrainAndSplineEngine.buildSceneMesh(
                        config = snap.terrainConfig,
                        sculptOffsets = snap.sculptHeightOffsets,
                        placedObjects = snap.placedObjects,
                        lootBeacons = snap.lootBeacons
                    )
                    terrainVertexBuffer = ByteBuffer
                        .allocateDirect(mesh.vertices.size * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer()
                        .apply {
                            put(mesh.vertices)
                            position(0)
                        }
                    terrainVertexCount = mesh.vertexCount
                }

                // Advance AI camera spline if active
                if (snap.autoNavigateSplines && snap.activeSplinePath.size >= 2 && snap.splineProgress < 1f) {
                    val nextProg = (snap.splineProgress + dtSec * 0.28f).coerceAtMost(1f)
                    onSplineTickProgress(nextProg)
                }

                // Pull zero-copy decoded ExoPlayer frames into GL_TEXTURE_EXTERNAL_OES
                if (primaryVideoFrameAvailable.compareAndSet(true, false)) {
                    runCatching { oesSurfaceTex0.updateTexImage() }
                }
                if (secondaryVideoFrameAvailable.compareAndSet(true, false)) {
                    runCatching { oesSurfaceTex1.updateTexImage() }
                }
                currentCrossFadeAlpha = stepCrossFadeAlpha(currentCrossFadeAlpha, crossFadeTargetSlot, dtSec)

                GLES32.glViewport(0, 0, viewportWidth, viewportHeight)
                val skyRgb = SimplexTerrainAndSplineEngine.hexToRgbFloats(
                    snap.terrainConfig.skyColorHex,
                    floatArrayOf(0.04f, 0.09f, 0.17f)
                )
                GLES32.glClearColor(skyRgb[0], skyRgb[1], skyRgb[2], 1f)
                GLES32.glClear(GLES32.GL_COLOR_BUFFER_BIT or GLES32.GL_DEPTH_BUFFER_BIT)

                // 1. Draw Zero-Copy Video Map Skybox Backdrop
                if (skyboxProgram != 0) {
                    GLES32.glDisable(GLES32.GL_DEPTH_TEST)
                    GLES32.glUseProgram(skyboxProgram)

                    val uSkyTop = GLES32.glGetUniformLocation(skyboxProgram, "uSkyColor")
                    val uAccent = GLES32.glGetUniformLocation(skyboxProgram, "uAccentColor")
                    val uHasVideo = GLES32.glGetUniformLocation(skyboxProgram, "uHasVideo")
                    val uCrossFade = GLES32.glGetUniformLocation(skyboxProgram, "uCrossFadeAlpha")
                    val uTex0 = GLES32.glGetUniformLocation(skyboxProgram, "uVideoTex0")
                    val uTex1 = GLES32.glGetUniformLocation(skyboxProgram, "uVideoTex1")

                    val accentRgb = SimplexTerrainAndSplineEngine.hexToRgbFloats(
                        snap.terrainConfig.accentColorHex,
                        floatArrayOf(0.22f, 0.74f, 0.97f)
                    )
                    GLES32.glUniform3f(uSkyTop, skyRgb[0], skyRgb[1], skyRgb[2])
                    GLES32.glUniform3f(uAccent, accentRgb[0], accentRgb[1], accentRgb[2])
                    GLES32.glUniform1f(uHasVideo, if (hasActiveVideoStream) 1f else 0f)
                    GLES32.glUniform1f(uCrossFade, currentCrossFadeAlpha)

                    GLES32.glActiveTexture(GLES32.GL_TEXTURE0)
                    GLES32.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexIds[0])
                    GLES32.glUniform1i(uTex0, 0)

                    GLES32.glActiveTexture(GLES32.GL_TEXTURE1)
                    GLES32.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexIds[1])
                    GLES32.glUniform1i(uTex1, 1)

                    skyboxQuadBuffer.position(0)
                    GLES32.glEnableVertexAttribArray(0)
                    GLES32.glVertexAttribPointer(0, 2, GLES32.GL_FLOAT, false, 16, skyboxQuadBuffer)
                    skyboxQuadBuffer.position(2)
                    GLES32.glEnableVertexAttribArray(1)
                    GLES32.glVertexAttribPointer(1, 2, GLES32.GL_FLOAT, false, 16, skyboxQuadBuffer)
                    GLES32.glDrawArrays(GLES32.GL_TRIANGLE_STRIP, 0, 4)
                    GLES32.glDisableVertexAttribArray(0)
                    GLES32.glDisableVertexAttribArray(1)
                    GLES32.glEnable(GLES32.GL_DEPTH_TEST)
                }

                // 2. Draw Lit Procedural Simplex Terrain, Bridges/Ruins & Rarity 3D Loot Beacons
                val pose = SimplexTerrainAndSplineEngine.computeCameraPose(snap, viewportWidth, viewportHeight)
                lastComputedPose = pose

                val vBuf = terrainVertexBuffer
                if (terrainProgram != 0 && vBuf != null && terrainVertexCount > 0) {
                    GLES32.glUseProgram(terrainProgram)
                    val uMvp = GLES32.glGetUniformLocation(terrainProgram, "uViewProj")
                    val uSunDir = GLES32.glGetUniformLocation(terrainProgram, "uSunDir")
                    GLES32.glUniformMatrix4fv(uMvp, 1, false, pose.viewProjMatrix, 0)

                    val azRad = (snap.terrainConfig.sunAzimuthDeg * PI / 180.0).toFloat()
                    val elRad = (snap.terrainConfig.sunElevationDeg * PI / 180.0).toFloat()
                    GLES32.glUniform3f(
                        uSunDir,
                        cos(elRad) * sin(azRad),
                        sin(elRad),
                        cos(elRad) * cos(azRad)
                    )

                    val strideBytes = ProceduralMeshBuffer.FLOATS_PER_VERTEX * 4
                    vBuf.position(0)
                    GLES32.glEnableVertexAttribArray(0)
                    GLES32.glVertexAttribPointer(0, 3, GLES32.GL_FLOAT, false, strideBytes, vBuf)

                    vBuf.position(3)
                    GLES32.glEnableVertexAttribArray(1)
                    GLES32.glVertexAttribPointer(1, 3, GLES32.GL_FLOAT, false, strideBytes, vBuf)

                    vBuf.position(6)
                    GLES32.glEnableVertexAttribArray(2)
                    GLES32.glVertexAttribPointer(2, 3, GLES32.GL_FLOAT, false, strideBytes, vBuf)

                    GLES32.glDrawArrays(GLES32.GL_TRIANGLES, 0, terrainVertexCount)

                    GLES32.glDisableVertexAttribArray(0)
                    GLES32.glDisableVertexAttribArray(1)
                    GLES32.glDisableVertexAttribArray(2)
                }

                EGL14.eglSwapBuffers(eglDisplay, eglSurface)

                // Honor 30 / 60 / 120 FPS frame pacing on Samsung Galaxy Note 20 5G
                val elapsedMs = System.currentTimeMillis() - frameStartMs
                val sleepMs = snap.fpsCap.frameIntervalMs - elapsedMs
                if (sleepMs > 1L && loopRunning.get()) {
                    try {
                        Thread.sleep(sleepMs)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "AdventureGlRenderer loop exited: ${t.message}")
        } finally {
            runCatching { onVideoSurfaceDestroyed() }
            runCatching { videoSurface0?.release() }
            runCatching { videoSurface1?.release() }
            runCatching { oesSurfaceTex0?.release() }
            runCatching { oesSurfaceTex1?.release() }
            runCatching {
                if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                    if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                    EGL14.eglTerminate(eglDisplay)
                }
            }
            if (releaseOutputSurfaceOnExit.get()) {
                runCatching { outputSurfaceTexture.release() }
            }
        }
    }

    private fun buildFullScreenQuadBuffer(): FloatBuffer {
        val data = floatArrayOf(
            -1f, -1f, 0f, 1f,
            1f, -1f, 1f, 1f,
            -1f, 1f, 0f, 0f,
            1f, 1f, 1f, 0f
        )
        return ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }
    }

    private fun compileShaderProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileSingleShader(GLES32.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileSingleShader(GLES32.GL_FRAGMENT_SHADER, fragmentSrc)
        if (vs == 0 || fs == 0) return 0
        val program = GLES32.glCreateProgram()
        GLES32.glAttachShader(program, vs)
        GLES32.glAttachShader(program, fs)
        GLES32.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES32.glGetProgramiv(program, GLES32.GL_LINK_STATUS, linkStatus, 0)
        GLES32.glDeleteShader(vs)
        GLES32.glDeleteShader(fs)
        if (linkStatus[0] == 0) {
            Log.w(TAG, "Shader link failed: ${GLES32.glGetProgramInfoLog(program)}")
            GLES32.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun compileSingleShader(type: Int, src: String): Int {
        val shader = GLES32.glCreateShader(type)
        if (shader == 0) return 0
        GLES32.glShaderSource(shader, src)
        GLES32.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES32.glGetShaderiv(shader, GLES32.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.w(TAG, "Shader compile failed: ${GLES32.glGetShaderInfoLog(shader)}")
            GLES32.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        private const val TAG = "AdventureGlRenderer"

        const val SKYBOX_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.999, 1.0);
            }
        """

        const val SKYBOX_FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision mediump float;
            in vec2 vUv;
            uniform samplerExternalOES uVideoTex0;
            uniform samplerExternalOES uVideoTex1;
            uniform vec3 uSkyColor;
            uniform vec3 uAccentColor;
            uniform float uHasVideo;
            uniform float uCrossFadeAlpha;
            out vec4 fragColor;
            void main() {
                vec3 horizonGrad = mix(uAccentColor * 0.42 + uSkyColor, uSkyColor * 0.45, clamp(1.0 - vUv.y, 0.0, 1.0));
                if (uHasVideo > 0.5) {
                    vec3 vid0 = texture(uVideoTex0, vUv).rgb;
                    vec3 vid1 = texture(uVideoTex1, vUv).rgb;
                    vec3 blendedVideo = mix(vid0, vid1, clamp(uCrossFadeAlpha, 0.0, 1.0));
                    fragColor = vec4(mix(horizonGrad, blendedVideo, 0.86), 1.0);
                } else {
                    fragColor = vec4(horizonGrad, 1.0);
                }
            }
        """

        const val TERRAIN_VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec3 aPosition;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in vec3 aColor;
            uniform mat4 uViewProj;
            uniform vec3 uSunDir;
            out vec3 vLitColor;
            void main() {
                vec3 norm = normalize(aNormal);
                float ndotl = max(dot(norm, normalize(uSunDir)), 0.0);
                float lighting = 0.34 + 0.72 * ndotl;
                vLitColor = aColor * lighting;
                gl_Position = uViewProj * vec4(aPosition, 1.0);
            }
        """

        const val TERRAIN_FRAGMENT_SHADER = """#version 300 es
            precision mediump float;
            in vec3 vLitColor;
            out vec4 fragColor;
            void main() {
                fragColor = vec4(vLitColor, 1.0);
            }
        """
    }
}
