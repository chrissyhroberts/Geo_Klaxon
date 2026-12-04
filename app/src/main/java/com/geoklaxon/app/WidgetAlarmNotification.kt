package com.geoklaxon.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import android.os.Handler
import android.os.Looper

object WidgetAlarmNotification {
    private const val CHANNEL="geo_klaxon_widget_alarm"
    private const val BASE_ID=9100
    const val ACTION_CANCEL="com.geoklaxon.WIDGET_ALARM_CANCEL"
    const val ACTION_DISARM=ACTION_CANCEL
    const val ACTION_ADD_MINUTE="com.geoklaxon.WIDGET_ALARM_ADD_MINUTE"
    const val ACTION_TOGGLE_PAUSE="com.geoklaxon.WIDGET_ALARM_TOGGLE_PAUSE"
    private val handler=Handler(Looper.getMainLooper())
    private val refreshers=mutableMapOf<Int,Runnable>()

    fun sync(context:Context,widgetId:Int,preset:AlarmPreset) {
        val c=context.applicationContext
        val manager=c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"GeoKlaxon widget alarms",NotificationManager.IMPORTANCE_LOW).apply {
            lockscreenVisibility=Notification.VISIBILITY_PUBLIC
        })
        refreshers.remove(widgetId)?.let(handler::removeCallbacks)
        if(!preset.enabled) { manager.cancel(BASE_ID+widgetId);return }
        val text=when {
            preset.timerPaused -> "PAUSED"
            preset.type==TriggerType.TIMER -> format(TimerMath.remainingSeconds(preset))
            preset.type==TriggerType.PLACE || preset.type==TriggerType.BOTH -> "ARMED • LOCATION"
            else -> "%02d:%02d".format(preset.hour,preset.minute)
        }
        val cancel=PendingIntent.getBroadcast(c,BASE_ID+widgetId,Intent(c,WidgetAlarmReceiver::class.java).apply {
            action=ACTION_CANCEL;putExtra("widget_id",widgetId)
            data=android.net.Uri.parse("geoklaxon://widget-disarm/$widgetId")
        },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder=NotificationCompat.Builder(c,CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(preset.name)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0,"CANCEL",cancel)
        if (preset.type==TriggerType.TIMER && !preset.timerPaused) {
            builder.setWhen(TimerMath.endAtMillis(preset)).setUsesChronometer(true).setChronometerCountDown(true)
        }
        if(preset.type==TriggerType.TIMER || preset.type==TriggerType.TIME || preset.type==TriggerType.PLACE || preset.type==TriggerType.BOTH) {
            val pause=PendingIntent.getBroadcast(c,BASE_ID+widgetId+20000,Intent(c,WidgetAlarmReceiver::class.java).apply {
                action=ACTION_TOGGLE_PAUSE;putExtra("widget_id",widgetId)
                data=android.net.Uri.parse("geoklaxon://widget-pause/$widgetId")
            },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val addMinute=PendingIntent.getBroadcast(c,BASE_ID+widgetId+10000,Intent(c,WidgetAlarmReceiver::class.java).apply {
                action=ACTION_ADD_MINUTE;putExtra("widget_id",widgetId)
                data=android.net.Uri.parse("geoklaxon://widget-add-minute/$widgetId")
            },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(0,if(preset.timerPaused) "RESUME" else "PAUSE",pause)
            if(preset.type==TriggerType.TIMER) builder.addAction(0,"+1 MIN",addMinute)
        }
        manager.notify(BASE_ID+widgetId,builder.build())
        if(preset.type==TriggerType.TIMER) {
            val tick=Runnable { WidgetAlarmStore.get(c,widgetId)?.let { sync(c,widgetId,it) } }
            refreshers[widgetId]=tick
            handler.postDelayed(tick,1000L)
        }
    }
    fun cancel(context:Context,widgetId:Int) {
        refreshers.remove(widgetId)?.let(handler::removeCallbacks)
        context.getSystemService(NotificationManager::class.java).cancel(BASE_ID+widgetId)
    }
    private fun format(seconds:Int):String = "%02d:%02d:%02d".format(java.util.Locale.getDefault(),seconds/3600,(seconds%3600)/60,seconds%60)
}
