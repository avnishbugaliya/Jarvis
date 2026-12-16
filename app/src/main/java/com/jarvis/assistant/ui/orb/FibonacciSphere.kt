package com.jarvis.assistant.ui.orb

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class SpherePoint(
    val x: Float,
    val y: Float,
    val z: Float
)

data class ProjectedPoint(
    val screenX: Float,
    val screenY: Float,
    val depth: Float,
    val scale: Float
)

object FibonacciSphere {

    const val DEFAULT_POINT_COUNT = 700

    fun generate(count: Int = DEFAULT_POINT_COUNT): List<SpherePoint> {
        val points = ArrayList<SpherePoint>(count)
        val goldenAngle = PI * (3.0 - sqrt(5.0))
        for (i in 0 until count) {
            val y = 1.0 - (i.toDouble() / (count - 1).coerceAtLeast(1)) * 2.0
            val radiusAtY = sqrt((1.0 - y * y).coerceAtLeast(0.0))
            val theta = goldenAngle * i
            val x = cos(theta) * radiusAtY
            val z = sin(theta) * radiusAtY
            points.add(SpherePoint(x.toFloat(), y.toFloat(), z.toFloat()))
        }
        return points
    }

    fun project(
        point: SpherePoint,
        rotY: Float,
        rotX: Float,
        radialMultiplier: Float,
        centerX: Float,
        centerY: Float,
        baseRadius: Float
    ): ProjectedPoint {
        val cosY = cos(rotY)
        val sinY = sin(rotY)
        val x1 = point.x * cosY + point.z * sinY
        val z1 = -point.x * sinY + point.z * cosY

        val cosX = cos(rotX)
        val sinX = sin(rotX)
        val y2 = point.y * cosX - z1 * sinX
        val z2 = point.y * sinX + z1 * cosX

        val perspective = 2.8f / (2.8f - z2 * 0.6f)
        val scaledRadius = baseRadius * radialMultiplier
        val screenX = centerX + x1 * scaledRadius * perspective
        val screenY = centerY + y2 * scaledRadius * perspective

        return ProjectedPoint(
            screenX = screenX,
            screenY = screenY,
            depth = z2,
            scale = perspective
        )
    }
}
