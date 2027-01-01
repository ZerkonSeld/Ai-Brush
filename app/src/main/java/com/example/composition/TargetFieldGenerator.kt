package com.example.composition

import com.example.domain.DrawPhase
import com.example.domain.GridPoint
import com.example.domain.RawStrokeCommand
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

data class TargetField(
    val theme: String,
    val darkness: DarknessGrid,
    val angleFieldDeg: FloatArray,
    val internalScaffoldRaw: List<RawStrokeCommand>,
    val gestureRaw: List<RawStrokeCommand>,
    val contourRaw: List<RawStrokeCommand>,
    val detailRaw: List<RawStrokeCommand>
)

/**
 * Generator bidang target + scaffold internal untuk mode cadangan (BUKAN AI).
 * Default: profil samping berjanggut dengan wajah terang, rambut & janggut & jubah gelap mengalir.
 */
object TargetFieldGenerator {

    private const val N = DarknessGrid.GRID_SIZE

    fun buildForTheme(theme: String): TargetField {
        val lower = theme.lowercase()
        return when {
            lower.contains("cat") || lower.contains("kucing") -> buildCatSilhouette(theme)
            lower.contains("mountain") || lower.contains("gunung") -> buildMountainLandscape(theme)
            else -> buildBeardedProfilePortrait(theme)
        }
    }

    /**
     * Profil samping pria berjanggut gaya scribble art manusia:
     * - Wajah terang (dibiarkan putih / kerapatan sangat rendah)
     * - Rambut, janggut, dan jubah gelap mengalir mengikuti arah bentuk
     * - Scaffold internal dahi-hidung-bibir-janggut TIDAK digambar ke canvas final
     */
    private fun buildBeardedProfilePortrait(theme: String): TargetField {
        val darkness = DarknessGrid(N)
        val angles = FloatArray(N * N) { 65f }

        // Batas kontur profil samping (x dari posisi y) — menghadap ke kanan
        fun profileEdgeX(y: Float): Float = when {
            y < 9f -> 22f + (y - 5f) * 1.4f
            y < 14f -> 27.6f + (y - 9f) * 0.48f     // dahi
            y < 17f -> 30.0f - (y - 14f) * 0.25f    // pangkal alis/mata
            y < 21.8f -> 29.3f + (y - 17f) * 0.78f  // batang hidung
            y < 23.0f -> 33.0f - (y - 21.8f) * 1.9f // bawah hidung
            y < 25.0f -> 30.7f + (y - 23.0f) * 0.65f// bibir atas
            y < 26.2f -> 32.0f - (y - 25.0f) * 1.1f // celah bibir
            y < 28.0f -> 30.7f + (y - 26.2f) * 0.55f// bibir bawah
            y < 30.6f -> 31.7f - (y - 28.0f) * 0.15f// dagu
            else -> 31.3f - (y - 30.6f) * 0.5f
        }

        for (gy in 0 until N) {
            val y = gy + 0.5f
            for (gx in 0 until N) {
                val x = gx + 0.5f
                var d = 0f
                var ang = 60f

                // 1. Massa rambut atas & belakang (mengalir melengkung elegan ke belakang bawah)
                val hairBackDist = ellipseDist(x, y, 19.2f, 15.8f, 10.4f, 11.4f)
                val hairTopDist = ellipseDist(x, y, 22.8f, 10.2f, 9.6f, 6.2f)
                val hairNapeDist = ellipseDist(x, y, 14.8f, 25.4f, 6.8f, 10.2f)
                val faceMask = ellipseDist(x, y, 27.5f, 21.0f, 5.7f, 7.6f)
                val isBehindHairline = x < (24.6f - (y - 12f) * 0.25f + sin(y * 0.34f) * 0.85f)

                if ((hairBackDist < 1.0f || hairTopDist < 1.0f || hairNapeDist < 1.0f) &&
                    (y < 12.2f || isBehindHairline) &&
                    faceMask > 0.78f
                ) {
                    val core = listOf(hairBackDist, hairTopDist, hairNapeDist).minOrNull() ?: 1f
                    // Gradasi mahkota sedikit lebih terang dari bayangan leher/telinga (volume 3D)
                    val crownLift = gaussian(x, y, 20.5f, 8.2f, 6.5f, 3.4f) * 0.22f
                    val napeDeep = gaussian(x, y, 17.5f, 24.5f, 5.0f, 6.5f) * 0.16f
                    val lockWave = sin((x * 0.42f - y * 0.28f)) * 0.11f
                    val strength = ((1.06f - core) * 1.12f - crownLift + napeDeep + lockWave).coerceIn(0.32f, 0.96f)
                    if (strength > d) {
                        d = strength
                        val radial = atan2((y - 19f).toDouble(), (x - 24f).toDouble()) * 180.0 / PI
                        ang = (radial.toFloat() + 88f + sin(y * 0.25f) * 7f)
                    }
                }

                // 2. Wajah terang (dahi, batang hidung, dan pipi atas dibiarkan putih bersih!)
                val profX = profileEdgeX(y)
                if (x in 21.5f..profX && y in 12.0f..29.2f && !isBehindHairline) {
                    val eyeHollow = gaussian(x, y, 27.6f, 18.0f, 1.5f, 0.85f) * 0.40f
                    val browShade = gaussian(x, y, 28.4f, 16.4f, 2.0f, 0.55f) * 0.36f
                    val templeShade = gaussian(x, y, 24.0f, 14.5f, 1.8f, 2.2f) * 0.28f
                    val cheekContour = gaussian(x, y, 24.2f, 23.6f, 2.4f, 2.4f) * 0.36f
                    val jawShadow = gaussian(x, y, 25.8f, 26.8f, 2.6f, 1.5f) * 0.44f
                    val noseUnder = gaussian(x, y, 30.8f, 22.8f, 1.5f, 0.55f) * 0.46f
                    val mouthLine = gaussian(x, y, 30.4f, 25.9f, 1.5f, 0.42f) * 0.48f
                    val faceShade = (eyeHollow + browShade + templeShade + cheekContour + jawShadow + noseUnder + mouthLine).coerceIn(0f, 0.72f)
                    // Bagian tengah wajah, dahi, dan pipi atas sengaja putih bersih
                    d = if (faceShade > 0.14f) faceShade else 0f
                    ang = when {
                        eyeHollow > 0.22f -> 12f
                        jawShadow > 0.20f -> 56f
                        else -> 72f
                    }
                }

                // 3. Massa janggut & kumis tebal melengkung alami (dari jambang ke ujung dagu)
                val beardMain = ellipseDist(x, y, 25.2f, 32.0f, 7.6f, 8.8f)
                val beardTip = ellipseDist(x, y, 28.1f, 36.2f, 4.9f, 6.8f)
                val jawLine = y > (24.2f + (x - 20f) * 0.38f)
                val insideProfileBottom = x <= (profX + 0.9f)
                val lipCutout = ellipseDist(x, y, 30.2f, 26.2f, 2.0f, 1.3f)
                if ((beardMain < 1.0f || beardTip < 1.0f) && jawLine && insideProfileBottom && lipCutout > 0.84f) {
                    val bCore = minOf(beardMain, beardTip)
                    val frontLight = gaussian(x, y, 30.5f, 33.5f, 2.4f, 4.5f) * 0.20f
                    val texture = sin(x * 0.78f + y * 0.14f) * 0.09f
                    val bDark = ((1.09f - bCore) * 1.08f + texture - frontLight).coerceIn(0.36f, 0.96f)
                    if (bDark > d) {
                        d = bDark
                        ang = 80f + (x - 26f) * 2.8f + sin(y * 0.28f) * 8f
                    }
                }
                // Kumis gelap melengkung
                val mustache = gaussian(x, y, 29.8f, 24.4f, 2.3f, 0.92f)
                if (mustache > 0.32f) {
                    d = maxOf(d, (mustache * 0.90f).coerceIn(0f, 0.94f))
                    ang = 24f + (x - 29f) * 5f
                }

                // 4. Leher & bayangan dalam bawah dagu
                if (x in 15.5f..26.5f && y in 27.0f..38.0f) {
                    val neckShadow = gaussian(x, y, 20.6f, 31.8f, 4.6f, 4.6f) * 0.90f
                    if (neckShadow > d) {
                        d = neckShadow.coerceIn(0f, 0.94f)
                        ang = 98f + (x - 20f) * 1.4f
                    }
                }

                // 5. Jubah & bahu gelap dengan lipatan kain diagonal halus
                val shoulderY = 34.4f + ((x - 19f) * (x - 19f)) * 0.036f
                val robeLeft = 4.2f + (48f - y) * 0.24f
                val robeRight = 39.2f - (48f - y) * 0.32f
                if (y >= shoulderY && y <= 49f && x in robeLeft..robeRight) {
                    val edgeFade = ((y - shoulderY) / 4.2f).coerceIn(0.28f, 1.0f)
                    val folds = sin((x * 0.42f - y * 0.38f)) * 0.14f + cos(x * 0.24f + y * 0.18f) * 0.08f
                    val collarHighlight = gaussian(x, y, 31.0f, 42.5f, 6.2f, 5.2f) * 0.26f
                    val leftDepth = gaussian(x, y, 12.5f, 44.0f, 6.5f, 5.0f) * 0.18f
                    val rDark = ((0.74f * edgeFade) + folds + leftDepth - collarHighlight).coerceIn(0.24f, 0.93f)
                    if (rDark > d) {
                        d = rDark
                        // Arah arsiran kain miring lembut & menyatu tanpa garis patah di tengah dada
                        val blend = ((x - 14f) / 14f).coerceIn(0f, 1f)
                        ang = 118f * (1f - blend) + 64f * blend
                    }
                }

                // 6. Telinga tipis di sela rambut
                val earRim = gaussian(x, y, 20.6f, 22.8f, 1.35f, 2.15f)
                if (earRim > 0.45f) {
                    d = (d * 0.32f).coerceIn(0.06f, 0.28f)
                    ang = 86f
                }

                darkness.set(gx, gy, d)
                angles[gy * N + gx] = ang
            }
        }

        // Scaffold internal: dahi-hidung-bibir-janggut + elips kranium (TIDAK PERNAH digambar ke final)
        val internalScaffold = listOf(
            RawStrokeCommand(
                points = listOf(
                    GridPoint(13.5f, 18.0f),
                    GridPoint(15.5f, 9.5f),
                    GridPoint(23.5f, 7.5f),
                    GridPoint(29.8f, 12.2f),
                    GridPoint(29.5f, 23.0f),
                    GridPoint(24.0f, 30.5f),
                    GridPoint(16.0f, 26.8f),
                    GridPoint(13.5f, 18.0f)
                ),
                phase = "CONSTRUCTION",
                region = "cranial_scaffold",
                targetValue = 0f,
                directionDeg = 0f,
                reason = "Elips kranium internal untuk proporsi kepala.",
                internalOnly = true,
                widthGrid = 0.25f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(28.0f, 11.0f),
                    GridPoint(30.4f, 16.5f),
                    GridPoint(33.2f, 21.8f),
                    GridPoint(31.8f, 26.0f),
                    GridPoint(30.8f, 30.6f),
                    GridPoint(28.8f, 39.5f)
                ),
                phase = "CONSTRUCTION",
                region = "profile_axis",
                targetValue = 0f,
                directionDeg = 84f,
                reason = "Sumbu internal dahi-hidung-bibir-janggut.",
                internalOnly = true,
                widthGrid = 0.25f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(15.0f, 18.0f),
                    GridPoint(31.0f, 18.0f)
                ),
                phase = "CONSTRUCTION",
                region = "eye_line",
                targetValue = 0f,
                directionDeg = 0f,
                reason = "Garis bantu internal tinggi mata.",
                internalOnly = true,
                widthGrid = 0.2f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(16.0f, 22.8f),
                    GridPoint(33.2f, 22.8f)
                ),
                phase = "CONSTRUCTION",
                region = "nose_line",
                targetValue = 0f,
                directionDeg = 0f,
                reason = "Garis bantu internal dasar hidung.",
                internalOnly = true,
                widthGrid = 0.2f
            )
        )

        // Gesture: 3 tarikan panjang halus penentu ritme kepala-janggut-bahu
        val gesture = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(27.5f, 8.2f), GridPoint(19.5f, 8.8f), GridPoint(12.2f, 16.5f), GridPoint(10.8f, 28.0f)),
                phase = "GESTURE",
                region = "hair_sweep",
                targetValue = 0.72f,
                directionDeg = 132f,
                reason = "Arah gerak utama massa rambut belakang.",
                widthGrid = 0.34f,
                pressure = 0.56f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(20.5f, 27.5f), GridPoint(23.2f, 34.5f), GridPoint(27.8f, 40.5f)),
                phase = "GESTURE",
                region = "beard_sweep",
                targetValue = 0.78f,
                directionDeg = 64f,
                reason = "Ritme ayunan rahang menuju ujung janggut.",
                widthGrid = 0.32f,
                pressure = 0.58f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(6.5f, 47.0f), GridPoint(13.5f, 38.0f), GridPoint(22.0f, 36.2f), GridPoint(35.0f, 45.0f)),
                phase = "GESTURE",
                region = "robe_sweep",
                targetValue = 0.68f,
                directionDeg = 18f,
                reason = "Garis gestur utama bahu dan jubah.",
                widthGrid = 0.36f,
                pressure = 0.52f
            )
        )

        // Contour: outline bersih ekspresif wajah, rambut, janggut, dan jubah
        val contour = listOf(
            RawStrokeCommand(
                points = listOf(
                    GridPoint(26.2f, 10.6f),
                    GridPoint(28.4f, 12.2f),
                    GridPoint(29.8f, 14.5f),
                    GridPoint(29.2f, 16.6f),
                    GridPoint(31.2f, 19.6f),
                    GridPoint(32.9f, 21.8f),
                    GridPoint(31.2f, 22.8f),
                    GridPoint(30.4f, 23.4f)
                ),
                phase = "CONTOUR",
                region = "face_profile_upper",
                targetValue = 0.78f,
                directionDeg = 76f,
                reason = "Kontur profil dahi sampai bawah hidung agar wajah terang tegas.",
                widthGrid = 0.36f,
                pressure = 0.94f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(29.9f, 24.4f),
                    GridPoint(31.5f, 25.0f),
                    GridPoint(30.6f, 26.0f),
                    GridPoint(31.3f, 27.1f),
                    GridPoint(30.5f, 28.4f),
                    GridPoint(31.1f, 30.8f),
                    GridPoint(29.8f, 35.8f),
                    GridPoint(28.2f, 41.2f)
                ),
                phase = "CONTOUR",
                region = "lips_beard_contour",
                targetValue = 0.85f,
                directionDeg = 86f,
                reason = "Kontur bibir, dagu, dan alur depan janggut.",
                widthGrid = 0.36f,
                pressure = 0.94f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(26.2f, 10.6f),
                    GridPoint(24.0f, 13.8f),
                    GridPoint(23.1f, 17.5f),
                    GridPoint(21.4f, 20.5f),
                    GridPoint(20.6f, 24.4f),
                    GridPoint(22.2f, 27.8f),
                    GridPoint(26.5f, 27.0f)
                ),
                phase = "CONTOUR",
                region = "hairline_jaw",
                targetValue = 0.8f,
                directionDeg = 104f,
                reason = "Batas terang wajah terhadap massa rambut dan jambang.",
                widthGrid = 0.32f,
                pressure = 0.84f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(29.5f, 16.5f),
                    GridPoint(27.2f, 16.2f),
                    GridPoint(25.6f, 16.8f)
                ),
                phase = "CONTOUR",
                region = "brow_line",
                targetValue = 0.88f,
                directionDeg = -8f,
                reason = "Garis alis tegas membentuk ekspresi profil.",
                widthGrid = 0.44f,
                pressure = 0.96f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(28.9f, 18.0f),
                    GridPoint(27.4f, 17.6f),
                    GridPoint(26.5f, 18.2f),
                    GridPoint(28.4f, 18.5f)
                ),
                phase = "CONTOUR",
                region = "eye_contour",
                targetValue = 0.9f,
                directionDeg = 5f,
                reason = "Bentuk mata profil samping yang tajam.",
                widthGrid = 0.32f,
                pressure = 0.94f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(28.2f, 7.2f),
                    GridPoint(20.5f, 5.2f),
                    GridPoint(12.8f, 9.8f),
                    GridPoint(9.8f, 18.8f),
                    GridPoint(9.2f, 28.5f),
                    GridPoint(11.4f, 34.5f)
                ),
                phase = "CONTOUR",
                region = "hair_silhouette",
                targetValue = 0.88f,
                directionDeg = 120f,
                reason = "Siluet luar rambut panjang bergelombang.",
                widthGrid = 0.38f,
                pressure = 0.88f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(12.2f, 34.8f),
                    GridPoint(7.2f, 39.2f),
                    GridPoint(4.8f, 48.0f)
                ),
                phase = "CONTOUR",
                region = "robe_left_edge",
                targetValue = 0.84f,
                directionDeg = 118f,
                reason = "Siluet kiri jubah bahu.",
                widthGrid = 0.38f,
                pressure = 0.88f
            ),
            RawStrokeCommand(
                points = listOf(
                    GridPoint(29.8f, 35.8f),
                    GridPoint(35.0f, 39.6f),
                    GridPoint(38.2f, 48.0f)
                ),
                phase = "CONTOUR",
                region = "robe_right_edge",
                targetValue = 0.82f,
                directionDeg = 56f,
                reason = "Siluet kanan jubah dada.",
                widthGrid = 0.38f,
                pressure = 0.88f
            )
        )

        // Detail: diizinkan HANYA setelah macroFormsReady == true
        val detail = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(28.7f, 17.8f), GridPoint(27.8f, 18.4f), GridPoint(26.9f, 18.1f)),
                phase = "DETAIL",
                region = "eye_pupil_accent",
                targetValue = 0.95f,
                directionDeg = 8f,
                reason = "Aksen pupil dan bayangan kelopak mata.",
                widthGrid = 0.42f,
                pressure = 0.98f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(30.2f, 22.8f), GridPoint(31.5f, 22.3f), GridPoint(32.3f, 22.6f)),
                phase = "DETAIL",
                region = "nostril_accent",
                targetValue = 0.9f,
                directionDeg = -14f,
                reason = "Aksen lubang hidung dan bayangan dasar hidung.",
                widthGrid = 0.4f,
                pressure = 0.92f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(27.2f, 24.4f), GridPoint(29.8f, 24.0f), GridPoint(31.6f, 24.9f)),
                phase = "DETAIL",
                region = "mustache_lock",
                targetValue = 0.9f,
                directionDeg = 18f,
                reason = "Serat kumis tegas mengikuti sudut bibir.",
                widthGrid = 0.44f,
                pressure = 0.9f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(24.0f, 31.8f), GridPoint(26.8f, 36.2f), GridPoint(28.8f, 41.8f)),
                phase = "DETAIL",
                region = "beard_lock_accent",
                targetValue = 0.92f,
                directionDeg = 72f,
                reason = "Ujung helai janggut terarah memberi tekstur manusiawi.",
                widthGrid = 0.45f,
                pressure = 0.92f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(21.4f, 33.4f), GridPoint(23.8f, 38.2f), GridPoint(25.2f, 43.2f)),
                phase = "DETAIL",
                region = "beard_shadow_lock",
                targetValue = 0.88f,
                directionDeg = 76f,
                reason = "Helai bayangan tengah janggut.",
                widthGrid = 0.42f,
                pressure = 0.88f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(20.6f, 21.0f), GridPoint(19.8f, 22.8f), GridPoint(20.8f, 24.5f)),
                phase = "DETAIL",
                region = "ear_accent",
                targetValue = 0.6f,
                directionDeg = 88f,
                reason = "Lengkung daun telinga halus di sela rambut.",
                widthGrid = 0.36f,
                pressure = 0.78f
            )
        )

        return TargetField(
            theme = theme,
            darkness = darkness,
            angleFieldDeg = angles,
            internalScaffoldRaw = internalScaffold,
            gestureRaw = gesture,
            contourRaw = contour,
            detailRaw = detail
        )
    }

    private fun buildCatSilhouette(theme: String): TargetField {
        val darkness = DarknessGrid(N)
        val angles = FloatArray(N * N) { 80f }

        for (gy in 0 until N) {
            val y = gy + 0.5f
            for (gx in 0 until N) {
                val x = gx + 0.5f
                val head = ellipseDist(x, y, 25f, 19f, 9f, 8f)
                val body = ellipseDist(x, y, 24f, 35f, 11f, 11.5f)
                val earL = triangleCheck(x, y, 16f, 16f, 18.5f, 7f, 23f, 12.5f)
                val earR = triangleCheck(x, y, 27f, 12.5f, 31.5f, 7f, 34f, 16f)
                val muzzleHighlight = gaussian(x, y, 25f, 21.5f, 3.8f, 2.5f)
                val chestHighlight = gaussian(x, y, 24f, 31.5f, 4.2f, 4.8f)

                var d = 0f
                if (head < 1f || body < 1f || earL || earR) {
                    d = 0.78f - muzzleHighlight * 0.55f - chestHighlight * 0.52f + sin(y * 0.5f) * 0.08f
                    angles[gy * N + gx] = atan2((y - 25f).toDouble(), (x - 25f).toDouble()).toFloat() * 180f / PI.toFloat() + 90f
                }
                darkness.set(gx, gy, d.coerceIn(0f, 0.94f))
            }
        }

        val scaffold = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(25f, 9f), GridPoint(25f, 46f)),
                phase = "CONSTRUCTION",
                region = "cat_axis",
                targetValue = 0f,
                directionDeg = 90f,
                reason = "Sumbu simetri internal kucing.",
                internalOnly = true
            )
        )
        val gesture = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(16f, 19f), GridPoint(25f, 11f), GridPoint(34f, 19f)),
                phase = "GESTURE",
                region = "cat_head_arc",
                targetValue = 0.7f,
                directionDeg = 0f,
                reason = "Gestur lengkung kepala kucing.",
                widthGrid = 0.6f
            )
        )
        val contour = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(16.5f, 17f), GridPoint(18.5f, 7.2f), GridPoint(23f, 12.2f), GridPoint(27f, 12.2f), GridPoint(31.5f, 7.2f), GridPoint(33.5f, 17f)),
                phase = "CONTOUR",
                region = "cat_ears_top",
                targetValue = 0.85f,
                directionDeg = 0f,
                reason = "Kontur telinga dan puncak kepala kucing.",
                widthGrid = 0.64f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(16f, 22f), GridPoint(13.5f, 34f), GridPoint(16f, 44f), GridPoint(32f, 44f), GridPoint(35f, 34f), GridPoint(34f, 22f)),
                phase = "CONTOUR",
                region = "cat_body_outline",
                targetValue = 0.85f,
                directionDeg = 85f,
                reason = "Siluet badan kucing duduk.",
                widthGrid = 0.64f
            )
        )
        val detail = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(21f, 22f), GridPoint(12f, 20.5f)),
                phase = "DETAIL",
                region = "whisker_left",
                targetValue = 0.8f,
                directionDeg = -10f,
                reason = "Kumis kiri kucing.",
                widthGrid = 0.35f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(29f, 22f), GridPoint(38f, 20.5f)),
                phase = "DETAIL",
                region = "whisker_right",
                targetValue = 0.8f,
                directionDeg = 10f,
                reason = "Kumis kanan kucing.",
                widthGrid = 0.35f
            )
        )
        return TargetField(theme, darkness, angles, scaffold, gesture, contour, detail)
    }

    private fun buildMountainLandscape(theme: String): TargetField {
        val darkness = DarknessGrid(N)
        val angles = FloatArray(N * N) { 35f }
        for (gy in 0 until N) {
            val y = gy + 0.5f
            for (gx in 0 until N) {
                val x = gx + 0.5f
                val peak1 = 14f + kotlin.math.abs(x - 18f) * 1.15f
                val peak2 = 19f + kotlin.math.abs(x - 34f) * 1.0f
                val ridge = minOf(peak1, peak2)
                if (y >= ridge && y < 44f) {
                    val sunlit = x < 18f || (x in 26f..34f)
                    val d = if (sunlit) 0.25f else 0.78f
                    darkness.set(gx, gy, d)
                    angles[gy * N + gx] = if (sunlit) 132f else 48f
                }
            }
        }
        val scaffold = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(2f, 38f), GridPoint(48f, 38f)),
                phase = "CONSTRUCTION",
                region = "horizon_line",
                targetValue = 0f,
                directionDeg = 0f,
                reason = "Garis cakrawala internal.",
                internalOnly = true
            )
        )
        val gesture = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(3f, 37f), GridPoint(18f, 14f), GridPoint(26f, 27f), GridPoint(34f, 19f), GridPoint(47f, 36f)),
                phase = "GESTURE",
                region = "ridge_flow",
                targetValue = 0.72f,
                directionDeg = 35f,
                reason = "Alur utama puncak pegunungan.",
                widthGrid = 0.6f
            )
        )
        val contour = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(3f, 38f), GridPoint(18f, 14f), GridPoint(28f, 33f)),
                phase = "CONTOUR",
                region = "peak_left_contour",
                targetValue = 0.85f,
                directionDeg = 55f,
                reason = "Kontur gunung utama.",
                widthGrid = 0.68f
            ),
            RawStrokeCommand(
                points = listOf(GridPoint(25f, 29f), GridPoint(34f, 19f), GridPoint(47f, 38f)),
                phase = "CONTOUR",
                region = "peak_right_contour",
                targetValue = 0.84f,
                directionDeg = 42f,
                reason = "Kontur gunung sekunder.",
                widthGrid = 0.65f
            )
        )
        val detail = listOf(
            RawStrokeCommand(
                points = listOf(GridPoint(18f, 14f), GridPoint(19.5f, 25f), GridPoint(18.2f, 34f)),
                phase = "DETAIL",
                region = "ridge_shadow_edge",
                targetValue = 0.9f,
                directionDeg = 88f,
                reason = "Punggung bayangan puncak utama.",
                widthGrid = 0.48f
            )
        )
        return TargetField(theme, darkness, angles, scaffold, gesture, contour, detail)
    }

    private fun ellipseDist(x: Float, y: Float, cx: Float, cy: Float, rx: Float, ry: Float): Float {
        val dx = (x - cx) / rx
        val dy = (y - cy) / ry
        return hypot(dx, dy)
    }

    private fun gaussian(x: Float, y: Float, cx: Float, cy: Float, sx: Float, sy: Float): Float {
        val dx = (x - cx) / sx
        val dy = (y - cy) / sy
        return exp(-(dx * dx + dy * dy) * 0.5f)
    }

    private fun triangleCheck(
        px: Float, py: Float,
        x1: Float, y1: Float,
        x2: Float, y2: Float,
        x3: Float, y3: Float
    ): Boolean {
        fun sign(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float): Float =
            (ax - cx) * (by - cy) - (bx - cx) * (ay - cy)
        val d1 = sign(px, py, x1, y1, x2, y2)
        val d2 = sign(px, py, x2, y2, x3, y3)
        val d3 = sign(px, py, x3, y3, x1, y1)
        val hasNeg = (d1 < 0f) || (d2 < 0f) || (d3 < 0f)
        val hasPos = (d1 > 0f) || (d2 > 0f) || (d3 > 0f)
        return !(hasNeg && hasPos)
    }
}
