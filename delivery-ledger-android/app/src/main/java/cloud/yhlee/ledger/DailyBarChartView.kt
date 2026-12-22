package cloud.yhlee.ledger

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import java.util.Locale

/**
 * 웹 대시보드(delivery.yhlee.cloud)와 동일한 배민(민트) + 쿠팡(블루) 일별 누적 막대 차트.
 */
class DailyBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var items: List<DailyStat> = emptyList()
    private val dp = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#24324E")
        strokeWidth = 1f * dp
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(4f * dp, 4f * dp), 0f)
    }

    private val baeminPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2AC1BC")
        style = Paint.Style.FILL
    }

    private val coupangPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3B82F6")
        style = Paint.Style.FILL
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textSize = 9.5f * dp
        textAlign = Paint.Align.CENTER
    }

    private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        textSize = 9.5f * dp
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B")
        textSize = 12f * dp
        textAlign = Paint.Align.CENTER
    }

    private val rect = RectF()

    fun setData(stats: List<DailyStat>) {
        // 모바일 가독성을 위해 최근 최대 14일 표시
        items = stats.filter { it.totalNet > 0 }.takeLast(14)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (items.isEmpty()) {
            canvas.drawText("표시할 일별 수익 데이터가 없습니다", w / 2f, h / 2f + 4f * dp, emptyPaint)
            return
        }

        val padTop = 20f * dp
        val padBottom = 22f * dp
        val padSide = 8f * dp
        val chartH = (h - padTop - padBottom).coerceAtLeast(24f * dp)
        val baseY = h - padBottom

        // 점선 가이드 3줄
        for (i in 0..2) {
            val y = padTop + (chartH * i / 2f)
            canvas.drawLine(padSide, y, w - padSide, y, gridPaint)
        }

        val maxVal = items.maxOf { it.totalNet }.coerceAtLeast(1000L).toFloat()
        val n = items.size
        val slotW = (w - padSide * 2f) / n.coerceAtLeast(1)
        val barW = (slotW * 0.56f).coerceIn(10f * dp, 28f * dp)
        val radius = 4f * dp

        for (i in items.indices) {
            val st = items[i]
            val cx = padSide + slotW * (i + 0.5f)
            val left = cx - barW / 2f
            val right = cx + barW / 2f

            val totalH = (st.totalNet / maxVal) * chartH
            val baeminH = (st.baeminNet / maxVal) * chartH
            val coupangH = (st.coupangNet / maxVal) * chartH

            // 아래쪽: 배민(민트)
            if (baeminH > 0.5f) {
                rect.set(left, baseY - baeminH, right, baseY)
                canvas.drawRoundRect(rect, radius, radius, baeminPaint)
            }
            // 위쪽: 쿠팡(블루)
            if (coupangH > 0.5f) {
                val top = (baseY - baeminH - coupangH).coerceAtLeast(padTop)
                val bottom = baseY - baeminH
                rect.set(left, top, right, bottom)
                canvas.drawRoundRect(rect, radius, radius, coupangPaint)
            }

            // 상단 금액 레이블 (공간 넉넉하거나 7개 이하일 때)
            if (n <= 8 || i == n - 1 || st.totalNet == items.maxOf { it.totalNet }) {
                val topY = (baseY - totalH - 5f * dp).coerceAtLeast(11f * dp)
                canvas.drawText(shortWon(st.totalNet), cx, topY, valPaint)
            }

            // 하단 날짜 MM/DD
            val shortDate = if (st.workDate.length >= 10) {
                "${st.workDate.substring(5, 7).toIntOrNull() ?: ""}/${st.workDate.substring(8, 10).toIntOrNull() ?: ""}"
            } else {
                st.workDate
            }
            if (n <= 10 || i % 2 == 0 || i == n - 1) {
                canvas.drawText(shortDate, cx, h - 5f * dp, labelPaint)
            }
        }
    }

    private fun shortWon(amount: Long): String {
        return when {
            amount >= 10_000L -> String.format(Locale.KOREA, "%.1f만", amount / 10_000.0)
            amount >= 1_000L -> String.format(Locale.KOREA, "%.1f천", amount / 1_000.0)
            else -> amount.toString()
        }
    }
}
