package com.localdiary.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.localdiary.app.MainActivity
import com.localdiary.app.R

/**
 * 누르면 오늘의 새 일기가 열리는 한 칸짜리 위젯(R9). 홈 화면은 남이 볼 수 있으므로 일기를 읽지도 보여주지도 않는다(A4).
 * 며칠 전에 그려 둔 것을 누를 수 있어 날짜를 담지 않는다. 오늘이 며칠인지는 앱이 열릴 때 구한다.
 */
class WriteWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.write_widget)
        views.setOnClickPendingIntent(R.id.write_widget, press(context))
        manager.updateAppWidget(ids, views)
    }

    private fun press(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java)
            .setAction(WRITE_TODAY)
            // 파일 창처럼 앱 위에 떠 있는 것을 닫고 켜져 있던 화면을 그대로 쓴다.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val WRITE_TODAY = "com.localdiary.app.action.WRITE_TODAY"
    }
}
