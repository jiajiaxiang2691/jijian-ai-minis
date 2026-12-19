package com.openminis.app.ui.chat

// 灰度圆点 3D 小球「正在思考」动画（Grok 质感）。
// 算法源自 ThinkingOrbs（MIT，github.com/haplollc/ThinkingOrbs，
// 其 globe 模式：经纬点阵球面 + 旋转倾斜投影 + 深度明暗 + z 排序），
// 在此精简移植，参数与 iOS ThinkingOrbView.swift 一致。

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/** 小球 + 「正在思考」灰字流光，无气泡。 */
@Composable
internal fun ThinkingOrbLabel() {
    val transition = rememberInfiniteTransition(label = "thinkingOrb")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12566, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "t",
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        ThinkingOrb(t = t.toDouble(), modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.width(7.dp))
        val phase = (sin(t.toDouble() * 2.2) + 1) / 2
        Text(
            text = "正在思考",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Gray.copy(alpha = (0.45 + 0.35 * phase).toFloat()),
                        Color.Gray.copy(alpha = 0.95f),
                        Color.Gray.copy(alpha = (0.45 + 0.35 * (1 - phase)).toFloat()),
                    ),
                ),
            ),
        )
    }
}

@Composable
internal fun ThinkingOrb(t: Double, modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    Canvas(modifier = modifier) {
        val side = minOf(size.width, size.height).toDouble()
        val cx = side / 2
        val cy = side / 2
        val radius = (side / 2) * 0.82
        val spin = 0.5
        val yaw = t * spin
        val tilt = 0.4 + 0.06 * sin(t * 0.35)
        val scan = t * (spin + (1.7 - spin) * 1.0)
        val rs = (side / 300).pow(0.6)
        val st = sin(tilt)
        val ct = cos(tilt)
        val sy = sin(yaw)
        val cyw = cos(yaw)

        data class Dot(val x: Double, val y: Double, val z: Double, val r: Double, val white: Double)
        val dots = mutableListOf<Dot>()
        val latRings = 17.0
        val lonDensity = 44.0
        for (li in 0..latRings.toInt()) {
            val lat = -PI / 2 + (li / latRings) * PI
            val cosLat = cos(lat)
            val sinLat = sin(lat)
            val lonCount = max(1, floor(abs(cosLat) * lonDensity + 0.5).toInt())
            for (lj in 0 until lonCount) {
                val lon = (lj.toDouble() / lonCount) * 2 * PI
                val x = cosLat * cos(lon)
                val y = sinLat
                val z = cosLat * sin(lon)
                val x1 = x * cyw + z * sy
                val z1 = -x * sy + z * cyw
                val y1 = y * ct - z1 * st
                val z2 = y * st + z1 * ct
                val depth = (z2 + 1) / 2
                val d = atan2(sin(lon + t * spin - scan), cos(lon + t * spin - scan))
                val boost = exp(-(d * d) / 0.18) * max(0.0, z2)
                dots.add(
                    Dot(
                        x = cx + x1 * radius,
                        y = cy - y1 * radius,
                        z = z2,
                        r = max(0.3, (0.6 + 1.7 * depth + 1.0 * boost) * rs),
                        white = 0.62 - 0.54 * depth,
                    ),
                )
            }
        }
        dots.sortBy { it.z }
        for (dot in dots) {
            val v = if (dark) 1 - dot.white else dot.white
            drawCircle(
                color = Color(v.toFloat(), v.toFloat(), v.toFloat()),
                radius = dot.r.toFloat(),
                center = Offset(dot.x.toFloat(), dot.y.toFloat()),
            )
        }
    }
}
