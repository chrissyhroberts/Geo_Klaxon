package com.geoklaxon.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.appwidget.AppWidgetManager
import java.time.Instant
import java.time.ZoneId

object WidgetAlarmScheduler {
    const val ACTION_FIRE="com.geoklaxon.WIDGET_ALARM_FIRE"
    private const val EXTRA_WIDGET="widget_id"
    internal fun pendingForReceiver(context:Context,widgetId:Int)=PendingIntent.getBroadcast(
        context,widgetId,Intent(context,WidgetAlarmReceiver::class.java).apply {
            action=ACTION_FIRE;putExtra(EXTRA_WIDGET,widgetId)
            data=android.net.Uri.parse("geoklaxon://widget-alarm/$widgetId")
        },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun toggle(context:Context,widgetId:Int,preset:AlarmPreset) {
        if(preset.enabled) {
            context.getSystemService(AlarmManager::class.java).cancel(pendingForReceiver(context,widgetId))
            if (preset.type==TriggerType.TIMER) {
                // Timer widgets have no saved configuration. Stopping one
                // returns the widget to its baseline launcher state.
                WidgetAlarmStore.remove(context,widgetId)
                WidgetAlarmStore.setPromptTimer(context,widgetId,false)
            } else WidgetAlarmStore.put(context,widgetId,preset.copy(enabled=false))
            WidgetAlarmNotification.cancel(context,widgetId)
            GeofenceRegistrar.requestSync(context)
            LocationMonitorService.sync(context)
        } else if(preset.type==TriggerType.PLACE || preset.type==TriggerType.BOTH) {
            WidgetAlarmStore.put(context,widgetId,preset.copy(enabled=true,mode=AlarmMode.ONE_SHOT))
            GeofenceRegistrar.requestSync(context)
            LocationMonitorService.sync(context)
            WidgetAlarmNotification.sync(context,widgetId,preset.copy(enabled=true,mode=AlarmMode.ONE_SHOT))
        } else start(context,widgetId,preset)
        WidgetProvider.refreshAll(context)
    }

    fun start(context:Context,widgetId:Int,preset:AlarmPreset) {
        if(preset.type==TriggerType.PLACE || preset.type==TriggerType.BOTH) return
        val now=System.currentTimeMillis()
        val active=preset.copy(
            enabled=true,mode=if(preset.type==TriggerType.TIMER) AlarmMode.ONE_SHOT else preset.mode,
            timerStartedAt=if(preset.type==TriggerType.TIMER) now else preset.timerStartedAt,
            timerEndAtMillis=if(preset.type==TriggerType.TIMER) now+preset.timerSeconds*1000L else preset.timerEndAtMillis,
            timerPaused=false,timerRemainingSeconds=0)
        WidgetAlarmStore.put(context,widgetId,active)
        val at=if(active.type==TriggerType.TIMER) now+active.timerSeconds*1000L
        else {
            val instant=Instant.ofEpochMilli(now)
            val lastFired=WidgetAlarmStore.lastFired(context,widgetId)
            if(lastFired<=0L || now-lastFired>=60_000L)
                ClockLogic.nextTimeWhenArmed(active,instant,ZoneId.systemDefault()).toEpochMilli()
            else ClockLogic.nextTime(active,instant,ZoneId.systemDefault()).toEpochMilli()
        }
        scheduleAt(context,widgetId,at)
        WidgetAlarmNotification.sync(context,widgetId,active)
    }

    /** Re-arm a transient widget timer after playback snooze without touching app presets. */
    fun snooze(context:Context,widgetId:Int,preset:AlarmPreset) {
        if(preset.type!=TriggerType.TIMER) return
        val now=System.currentTimeMillis()
        val seconds=preset.snoozeMinutes*60
        val snoozed=preset.copy(
            enabled=true,mode=AlarmMode.ONE_SHOT,
            timerStartedAt=now,timerEndAtMillis=now+seconds*1000L,
            timerPaused=false,timerRemainingSeconds=seconds)
        WidgetAlarmStore.put(context,widgetId,snoozed)
        scheduleAt(context,widgetId,snoozed.timerEndAtMillis)
        WidgetAlarmNotification.sync(context,widgetId,snoozed)
        WidgetProvider.refreshAll(context)
    }

    private fun scheduleAt(context:Context,widgetId:Int,at:Long) {
        val alarm=context.getSystemService(AlarmManager::class.java)
        val operation=pendingForReceiver(context,widgetId)
        try {
            if(Build.VERSION.SDK_INT<31 || alarm.canScheduleExactAlarms()) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,operation)
            else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,operation)
        } catch(_:SecurityException) { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,operation) }
    }

    fun addMinute(context:Context,widgetId:Int,preset:AlarmPreset) {
        if(preset.type!=TriggerType.TIMER || !preset.enabled) return
        val now=System.currentTimeMillis()
        val updated=TimerMath.extend(preset,now) ?: return
        WidgetAlarmStore.put(context,widgetId,updated)
        if (!updated.timerPaused) {
            val at=TimerMath.endAtMillis(updated,now)
            scheduleAt(context,widgetId,at)
        }
        WidgetAlarmNotification.sync(context,widgetId,updated)
        WidgetProvider.refreshAll(context)
    }

    fun togglePause(context:Context,widgetId:Int,preset:AlarmPreset) {
        if(!preset.enabled) return
        if(preset.type!=TriggerType.TIMER) {
            if(preset.timerPaused) {
                if(preset.type==TriggerType.TIME) start(context,widgetId,preset.copy(timerPaused=false))
                else {
                    val resumed=preset.copy(timerPaused=false)
                    WidgetAlarmStore.put(context,widgetId,resumed)
                    GeofenceRegistrar.requestSync(context)
                    LocationMonitorService.sync(context)
                    WidgetAlarmNotification.sync(context,widgetId,resumed)
                }
            } else {
                val paused=preset.copy(timerPaused=true)
                context.getSystemService(AlarmManager::class.java).cancel(pendingForReceiver(context,widgetId))
                WidgetAlarmStore.put(context,widgetId,paused)
                if(preset.type==TriggerType.PLACE || preset.type==TriggerType.BOTH) {
                    GeofenceRegistrar.requestSync(context)
                    LocationMonitorService.sync(context)
                }
                WidgetAlarmNotification.sync(context,widgetId,paused)
            }
            WidgetProvider.refreshAll(context)
            return
        }
        if(preset.timerPaused) {
            val remaining=preset.timerRemainingSeconds.coerceAtLeast(0)
            val now=System.currentTimeMillis()
            val resumed=preset.copy(
                timerStartedAt=now,timerEndAtMillis=now+remaining*1000L,
                timerPaused=false,timerRemainingSeconds=remaining)
            WidgetAlarmStore.put(context,widgetId,resumed)
            if(remaining>0) scheduleAt(context,widgetId,resumed.timerEndAtMillis)
            WidgetAlarmNotification.sync(context,widgetId,resumed)
        } else {
            val paused=preset.copy(
                timerStartedAt=0L,timerEndAtMillis=0L,
                timerPaused=true,timerRemainingSeconds=TimerMath.remainingSeconds(preset))
            context.getSystemService(AlarmManager::class.java).cancel(pendingForReceiver(context,widgetId))
            WidgetAlarmStore.put(context,widgetId,paused)
            WidgetAlarmNotification.sync(context,widgetId,paused)
        }
        WidgetProvider.refreshAll(context)
    }

    fun restore(context:Context) {
        val manager=AppWidgetManager.getInstance(context)
        WidgetProvider.allWidgetIds(context).forEach { widgetId ->
            val preset=WidgetAlarmStore.get(context,widgetId) ?: return@forEach
            val alarm=context.getSystemService(AlarmManager::class.java)
            if(!preset.enabled || preset.timerPaused || (preset.type!=TriggerType.TIME && preset.type!=TriggerType.TIMER)) {
                alarm.cancel(pendingForReceiver(context,widgetId))
                if(preset.enabled && preset.timerPaused) WidgetAlarmNotification.sync(context,widgetId,preset)
                else WidgetAlarmNotification.cancel(context,widgetId)
                return@forEach
            }
            val at=if(preset.type==TriggerType.TIMER) TimerMath.endAtMillis(preset)
            else ClockLogic.nextTime(preset,Instant.now(),ZoneId.systemDefault()).toEpochMilli()
            try {
                if(Build.VERSION.SDK_INT<31 || alarm.canScheduleExactAlarms()) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pendingForReceiver(context,widgetId))
                else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pendingForReceiver(context,widgetId))
            } catch(_:SecurityException) { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pendingForReceiver(context,widgetId)) }
            WidgetAlarmNotification.sync(context,widgetId,preset)
        }
    }
}

class WidgetAlarmReceiver:BroadcastReceiver() {
    override fun onReceive(context:Context,intent:Intent) {
        if(intent.action==WIDGET_TIMER_ALREADY_RUNNING) return
        val widgetId=intent.getIntExtra("widget_id",AppWidgetManager.INVALID_APPWIDGET_ID)
        val preset=WidgetAlarmStore.get(context,widgetId) ?: return
        if(intent.action==WidgetAlarmNotification.ACTION_CANCEL) {
            context.getSystemService(AlarmManager::class.java).cancel(WidgetAlarmScheduler.pendingForReceiver(context,widgetId))
            WidgetAlarmStore.remove(context,widgetId)
            WidgetAlarmStore.setPromptTimer(context,widgetId,false)
            WidgetAlarmNotification.cancel(context,widgetId)
            GeofenceRegistrar.requestSync(context)
            LocationMonitorService.sync(context)
            WidgetProvider.refreshAll(context)
            return
        }
        if(intent.action==WidgetAlarmNotification.ACTION_ADD_MINUTE) {
            WidgetAlarmScheduler.addMinute(context,widgetId,preset)
            return
        }
        if(intent.action==WidgetAlarmNotification.ACTION_TOGGLE_PAUSE) {
            WidgetAlarmScheduler.togglePause(context,widgetId,preset)
            return
        }
        if(intent.action!=WidgetAlarmScheduler.ACTION_FIRE) return
        val repeats=preset.type==TriggerType.TIME && preset.mode==AlarmMode.REPEAT
        context.getSystemService(AlarmManager::class.java).cancel(WidgetAlarmScheduler.pendingForReceiver(context,widgetId))
        if (preset.type==TriggerType.TIMER) {
            // Keep a zeroed, enabled runtime record while playback is ringing.
            // Snooze needs that widget-owned record to put the countdown back.
            WidgetAlarmStore.put(context,widgetId,preset.copy(
                enabled=true,timerStartedAt=0L,timerEndAtMillis=System.currentTimeMillis(),
                timerPaused=true,timerRemainingSeconds=0))
            WidgetAlarmStore.setPromptTimer(context,widgetId,false)
        } else if(repeats) {
            // Keep weekly widget alarms armed and schedule their next occurrence.
            WidgetAlarmScheduler.start(context,widgetId,preset.copy(enabled=true))
        } else {
            WidgetAlarmStore.put(context,widgetId,preset.copy(enabled=false))
            WidgetAlarmNotification.cancel(context,widgetId)
        }
        if(preset.type==TriggerType.TIMER) WidgetAlarmNotification.cancel(context,widgetId)
        LocationMonitorService.sync(context)
        AlarmPlaybackService.start(context,preset.copy(enabled=true),widgetId)
        WidgetProvider.refreshAll(context)
    }
}
