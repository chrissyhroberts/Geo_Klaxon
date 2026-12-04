package com.geoklaxon.app

import android.content.Context
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

/** Widget-only alarm configuration; these presets never appear in the app alarm list. */
object WidgetAlarmStore {
    private const val PREFS="geo_klaxon_widget_alarms"
    private fun key(id:Int)="config:$id"
    private fun promptKey(id:Int)="prompt_timer:$id"
    fun get(context:Context,widgetId:Int):AlarmPreset? {
        val encoded=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString(key(widgetId),null)
            ?: return null
        return runCatching {
            ObjectInputStream(ByteArrayInputStream(Base64.decode(encoded,Base64.DEFAULT))).use {
                it.readObject() as AlarmPreset
            }
        }.getOrNull()
    }
    fun put(context:Context,widgetId:Int,preset:AlarmPreset) {
        val bytes=ByteArrayOutputStream().also { output -> ObjectOutputStream(output).use { it.writeObject(preset) } }.toByteArray()
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
            .putString(key(widgetId),Base64.encodeToString(bytes,Base64.NO_WRAP)).commit()
    }
    fun remove(context:Context,widgetId:Int) { context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().remove(key(widgetId)).commit() }
    fun promptTimer(context:Context,widgetId:Int)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getBoolean(promptKey(widgetId),false)
    fun setPromptTimer(context:Context,widgetId:Int,value:Boolean)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putBoolean(promptKey(widgetId),value).commit()
    fun kind(context:Context,widgetId:Int):WidgetKind = runCatching {
        WidgetKind.valueOf(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString("kind:$widgetId",WidgetKind.TIMER.name)!!)
    }.getOrDefault(WidgetKind.TIMER)
    fun setKind(context:Context,widgetId:Int,value:WidgetKind)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putString("kind:$widgetId",value.name).commit()
    fun isInside(context:Context,widgetId:Int)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getBoolean("inside:$widgetId",false)
    fun setInside(context:Context,widgetId:Int,value:Boolean)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putBoolean("inside:$widgetId",value).commit()
    fun lastFired(context:Context,widgetId:Int)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getLong("last:$widgetId",0L)
    fun setLastFired(context:Context,widgetId:Int,time:Long)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putLong("last:$widgetId",time).commit()
}
