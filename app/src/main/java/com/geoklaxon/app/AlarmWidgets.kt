package com.geoklaxon.app

import android.app.Activity
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.location.LocationServices
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class WidgetKind { TIMER, TIME, GEO }
private enum class TimeWidgetSchedule { NEXT, DAYS }
private enum class WidgetSoundProfile(val label:String) {
    BEEP_ONLY("BEEP ONLY"),
    RANDOM("RANDOM"),
    SKUNK("SKUNK")
}
internal const val WIDGET_TIMER_ALREADY_RUNNING="com.geoklaxon.WIDGET_TIMER_ALREADY_RUNNING"

private fun AlarmPreset.withWidgetSound(profile:WidgetSoundProfile):AlarmPreset = when(profile) {
    WidgetSoundProfile.BEEP_ONLY -> copy(
        intensity=AlarmIntensity.SUBTLE,beepLevel=90,ringLevel=0,noiseLevel=0,
        voiceLevel=0,screamLevel=0,inverseSineLevel=0)
    WidgetSoundProfile.RANDOM -> copy(
        intensity=AlarmIntensity.SERIOUS,beepLevel=65,ringLevel=75,noiseLevel=55,
        voiceLevel=85,screamLevel=35,inverseSineLevel=25)
    WidgetSoundProfile.SKUNK -> copy(
        intensity=AlarmIntensity.SKUNK,beepLevel=95,ringLevel=95,noiseLevel=75,
        voiceLevel=100,screamLevel=90,inverseSineLevel=95)
}

@Composable
private fun WidgetSoundProfilePicker(selected:WidgetSoundProfile,onSelected:(WidgetSoundProfile)->Unit) {
    Text("KLAXON SOUND",color=Color.Cyan,fontWeight=FontWeight.Black)
    Text("Choose what this widget plays when it fires.",color=Color.LightGray,fontSize=12.sp)
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        WidgetSoundProfile.entries.forEach { profile ->
            FilterChip(
                selected=selected==profile,
                onClick={onSelected(profile)},
                label={Text(profile.label,fontSize=9.sp)},
                modifier=Modifier.weight(1f)
            )
        }
    }
}

@Composable
internal fun SelectAllNameField(
    fieldKey:Any,
    initial:String,
    label:String,
    modifier:Modifier=Modifier.fillMaxWidth(),
    onTextChange:(String)->Unit
) {
    var value by remember(fieldKey) { mutableStateOf(TextFieldValue(initial)) }
    OutlinedTextField(
        value=value,
        onValueChange={next -> value=next;onTextChange(next.text)},
        label={Text(label)},
        singleLine=true,
        modifier=modifier.onFocusChanged { focus ->
            if(focus.isFocused) value=value.copy(selection=TextRange(0,value.text.length))
        }
    )
}

/** Each widget instance stores an explicit preset UUID, never an unstable list index. */
open class WidgetProvider(private val providerKind:WidgetKind=WidgetKind.TIMER): AppWidgetProvider() {
    companion object {
        private const val TOGGLE="com.geoklaxon.WIDGET_TOGGLE"
        private val handler=Handler(Looper.getMainLooper())
        private var refreshContext:Context?=null
        private val liveRefresh=Runnable { refreshContext?.let { refreshAll(it) } }
        fun allWidgetIds(c:Context):List<Int> {
            val mgr=AppWidgetManager.getInstance(c)
            val providers=listOf(TimerWidgetProvider::class.java,TimeWidgetProvider::class.java,GeoWidgetProvider::class.java)
            return providers.flatMap { provider -> mgr.getAppWidgetIds(ComponentName(c,provider)).toList() }.distinct()
        }
        private fun receiverClass(c:Context,widgetId:Int):Class<*> {
            val provider=AppWidgetManager.getInstance(c).getAppWidgetInfo(widgetId)?.provider?.className.orEmpty()
            return when {
                provider.endsWith("TimeWidgetProvider") -> TimeWidgetProvider::class.java
                provider.endsWith("GeoWidgetProvider") -> GeoWidgetProvider::class.java
                else -> TimerWidgetProvider::class.java
            }
        }
        fun refreshAll(c: Context) {
            val mgr=AppWidgetManager.getInstance(c)
            val ids=allWidgetIds(c)
            ids.forEach { update(c,mgr,it) }
            handler.removeCallbacks(liveRefresh)
            val liveWidgetAlarm=ids.any { WidgetAlarmStore.get(c,it)?.let { preset ->
                preset.enabled && !preset.timerPaused && (preset.type==TriggerType.TIME || preset.type==TriggerType.TIMER)
            }==true }
            if(AlarmStore(c).list().any { it.enabled && it.type==TriggerType.TIMER } || liveWidgetAlarm) {
                refreshContext=c.applicationContext
                handler.postDelayed(liveRefresh,1000L)
            } else refreshContext=null
        }
        fun update(c:Context,manager:AppWidgetManager,widgetId:Int) {
            if(isLargeWidget(c,widgetId)) {
                renderDashboard(c,manager,widgetId)
                return
            }
            // Widgets are transient instances. They must never fall back to, or
            // mutate, the app's saved alarm library.
            val timerWidget=timerWidgetFor(c,widgetId)
            val stored=WidgetAlarmStore.get(c,widgetId)
            if (timerWidget && stored?.type==TriggerType.TIMER && !stored.enabled) {
                // Disabled timer records are only legacy/stale runtime state.
                WidgetAlarmStore.remove(c,widgetId)
                WidgetAlarmStore.setPromptTimer(c,widgetId,false)
            }
            val a=if (timerWidget && stored?.type==TriggerType.TIMER && !stored.enabled) null else stored
            // A saved place target may remain on the widget while disarmed, but it
            // must not trigger GPS reads until the one-shot is actually armed.
            val needsLocation=a?.enabled==true && (a.type==TriggerType.PLACE || a.type==TriggerType.BOTH)
            val hasLocation=ContextCompat.checkSelfPermission(c,android.Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(c,android.Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
            render(c,manager,widgetId,a,null,loading=needsLocation && hasLocation)
            if(needsLocation && hasLocation) {
                LocationServices.getFusedLocationProviderClient(c).lastLocation
                    .addOnSuccessListener { location ->
                        val current=WidgetAlarmStore.get(c,widgetId)
                        render(c,manager,widgetId,current,location,loading=false)
                    }
                    .addOnFailureListener {
                        render(c,manager,widgetId,a,null,loading=false)
                    }
            }
        }
        private fun render(c:Context,manager:AppWidgetManager,widgetId:Int,a:AlarmPreset?,location:Location?,loading:Boolean) {
            val rv=RemoteViews(c.packageName,R.layout.widget_alarm)
            val timerWidget=timerWidgetFor(c,widgetId)
            val geoWidget=AppWidgetManager.getInstance(c).getAppWidgetInfo(widgetId)?.provider?.className?.endsWith("GeoWidgetProvider")==true
            val title=when {
                AppWidgetManager.getInstance(c).getAppWidgetInfo(widgetId)?.provider?.className?.endsWith("TimeWidgetProvider")==true -> "Alarm"
                AppWidgetManager.getInstance(c).getAppWidgetInfo(widgetId)?.provider?.className?.endsWith("GeoWidgetProvider")==true -> "geoklaxon"
                else -> "timer"
            }
            rv.setTextViewText(R.id.widget_title,title)
            val blocked=geoWidget && a?.enabled==true && !a.timerPaused &&
                (a.type==TriggerType.PLACE || a.type==TriggerType.BOTH) && !GeofenceRegistrar.hasPermission(c)
            rv.setTextViewText(R.id.widget_toggle, when {
                a==null->if(timerWidgetFor(c,widgetId)) "TAP TO START" else "TAP TO SET UP"
                blocked->"CHECK PERMISSIONS"
                a.enabled->if(a.timerPaused) "RESUME" else "PAUSE"
                else->"OFF • TAP TO ARM"
            })
            rv.setTextColor(R.id.widget_toggle, if(a?.enabled==true)android.graphics.Color.rgb(122,255,57) else android.graphics.Color.rgb(0,240,240))
            rv.setTextViewText(R.id.widget_distance,zoneDistance(a,location,loading))
            val timer=a?.type==TriggerType.TIMER && a.enabled
            rv.setViewVisibility(R.id.widget_countdown,if(timer) android.view.View.VISIBLE else android.view.View.GONE)
            if(timer && a!=null) {
                val remaining=timerRemaining(a)
                rv.setTextViewText(R.id.widget_countdown,formatWidgetCountdown(remaining))
                rv.setTextViewText(R.id.widget_update,if(a.timerPaused) "PAUSED" else "RUNNING")
            } else rv.setTextViewText(R.id.widget_update,when {
                a==null && timerWidgetFor(c,widgetId) -> "READY"
                a?.type==TriggerType.TIMER -> "READY"
                a?.type==TriggerType.TIME -> scheduledText(a)
                else -> locationUpdate(location)
            })
            val intent=if(timerWidget) Intent(c,WidgetTimerSetupActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widgetId)
            } else if(a==null) Intent(c,WidgetSetupActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widgetId)
            } else Intent(c,receiverClass(c,widgetId)).apply {
                action=TOGGLE;data=Uri.parse("geoklaxon://widget/$widgetId")
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widgetId)
            }
            val pending=when {
                blocked -> PendingIntent.getActivity(c,widgetId+300000,
                    Intent(c,WidgetPermissionActivity::class.java).apply {
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widgetId)
                    },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                a?.enabled==true -> PendingIntent.getBroadcast(c,widgetId,
                    Intent(c,WidgetAlarmReceiver::class.java).apply {
                        action=WidgetAlarmNotification.ACTION_TOGGLE_PAUSE
                        putExtra("widget_id",widgetId)
                        data=Uri.parse("geoklaxon://widget-pause/$widgetId")
                    },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                timerWidget || a==null -> PendingIntent.getActivity(c,widgetId,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                else -> PendingIntent.getBroadcast(c,widgetId,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            rv.setOnClickPendingIntent(R.id.widget_root,pending)
            val disarm=PendingIntent.getBroadcast(c,100000+widgetId,
                Intent(c,WidgetAlarmReceiver::class.java).apply {
                    action=WidgetAlarmNotification.ACTION_CANCEL
                    putExtra("widget_id",widgetId)
                    data=Uri.parse("geoklaxon://widget-disarm/$widgetId")
                },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            rv.setViewVisibility(R.id.widget_disarm,if(a?.enabled==true) android.view.View.VISIBLE else android.view.View.GONE)
            rv.setOnClickPendingIntent(R.id.widget_disarm,disarm)
            manager.updateAppWidget(widgetId,rv)
        }
        private fun isLargeWidget(c:Context,widgetId:Int):Boolean {
            val options=AppWidgetManager.getInstance(c).getAppWidgetOptions(widgetId)
            return options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,0)>=100 &&
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,0)>=100
        }
        private fun renderDashboard(c:Context,manager:AppWidgetManager,widgetId:Int) {
            val active=(AlarmStore(c).list().filter { it.enabled }+
                allWidgetIds(c).mapNotNull { id -> WidgetAlarmStore.get(c,id) }.filter { it.enabled })
                .distinctBy { it.id }
                .take(5)
            val body=if(active.isEmpty()) "NO ACTIVE ALARMS" else active.joinToString("\n") { preset ->
                when(preset.type) {
                    TriggerType.TIMER -> "${preset.name.take(16)}  ${formatWidgetCountdown(TimerMath.remainingSeconds(preset)).replace("\n"," ")}"
                    TriggerType.TIME -> "${preset.name.take(16)}  ${scheduledText(preset)}"
                    else -> "${preset.name.take(16)}  ARMED"
                }
            }
            val rv=RemoteViews(c.packageName,R.layout.widget_dashboard)
            rv.setTextViewText(R.id.dashboard_body,body)
            val open=PendingIntent.getActivity(c,100000+widgetId,Intent(c,MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            rv.setOnClickPendingIntent(R.id.dashboard_root,open)
            manager.updateAppWidget(widgetId,rv)
        }
        private fun timerWidgetFor(c:Context,widgetId:Int):Boolean =
            AppWidgetManager.getInstance(c).getAppWidgetInfo(widgetId)?.provider?.className?.endsWith("TimerWidgetProvider")==true
        private fun zoneDistance(a:AlarmPreset?,location:Location?,loading:Boolean):String {
            if(a==null) return "READY"
            if(a.type==TriggerType.TIME) return scheduledText(a)
            if(a.type==TriggerType.TIMER) return if(a.enabled) a.name.take(18) else "READY"
            if(loading) return "UPDATING GPS…"
            if(location==null) return "DISTANCE UNKNOWN"
            val centre=LatLon(a.latitude,a.longitude)
            val distance=GeoMath.metresBetween(LatLon(location.latitude,location.longitude),centre)
            if(distance<=a.radiusMetres) return "● IN HOTZONE"
            val edge=(distance-a.radiusMetres).coerceAtLeast(0.0)
            return if(edge>=1000) "%.1f km TO ZONE".format(Locale.getDefault(),edge/1000.0)
            else "${edge.roundToInt()} m TO ZONE"
        }
        private fun scheduledText(a:AlarmPreset):String {
            val instant=runCatching {
                if(a.type==TriggerType.TIMER) {
                    Instant.ofEpochMilli(TimerMath.endAtMillis(a))
                } else ClockLogic.nextTime(a,Instant.now(),ZoneId.systemDefault())
            }.getOrNull()
            return instant?.let { SimpleDateFormat("EEE HH:mm",Locale.getDefault()).format(Date.from(it)) } ?: "TIME UNAVAILABLE"
        }
        private fun timerRemaining(a:AlarmPreset):Int {
            return TimerMath.remainingSeconds(a)
        }
        private fun formatWidgetCountdown(seconds:Int):String {
            val days=seconds/86400
            val hours=(seconds%86400)/3600
            val minutes=(seconds%3600)/60
            val secs=seconds%60
            return if(days>0) "%dd %02d:%02d:%02d".format(Locale.getDefault(),days,hours,minutes,secs)
            else "%02d:%02d:%02d".format(Locale.getDefault(),hours,minutes,secs)
        }
        private fun locationUpdate(location:Location?):String = if(location==null) "GPS: NO FIX"
        else "GPS: ${SimpleDateFormat("HH:mm",Locale.getDefault()).format(Date(location.time))}"
    }
    override fun onUpdate(c:Context,mgr:AppWidgetManager,ids:IntArray) { ids.forEach{update(c,mgr,it)} }
    override fun onAppWidgetOptionsChanged(c:Context,mgr:AppWidgetManager,widgetId:Int,newOptions:android.os.Bundle) {
        update(c,mgr,widgetId)
    }
    override fun onReceive(c:Context,intent:Intent) {
        super.onReceive(c,intent)
        if(intent.action!=TOGGLE) return
        val widgetId=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID)
        val widgetPreset=WidgetAlarmStore.get(c,widgetId)
        if(widgetPreset!=null) {
            WidgetAlarmScheduler.toggle(c,widgetId,widgetPreset)
            return
        }
    }
    override fun onDeleted(c:Context,ids:IntArray) { ids.forEach{AlarmStore(c).forgetWidget(it);WidgetAlarmStore.remove(c,it);WidgetAlarmStore.setPromptTimer(c,it,false);WidgetAlarmNotification.cancel(c,it)} }
}

class TimerWidgetProvider:WidgetProvider(WidgetKind.TIMER)
class TimeWidgetProvider:WidgetProvider(WidgetKind.TIME)
class GeoWidgetProvider:WidgetProvider(WidgetKind.GEO)

class WidgetSetupActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(Activity.RESULT_CANCELED)
        fun finishConfiguration() {
            setResult(Activity.RESULT_OK,Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widgetId))
            // Widget setup is launched from the home screen. Do not reveal an
            // existing GeoKlaxon task underneath when setup completes.
            finishAndRemoveTask()
        }
        val providerName=AppWidgetManager.getInstance(this).getAppWidgetInfo(widgetId)?.provider?.className.orEmpty()
        val setupKind=runCatching { WidgetKind.valueOf(intent.getStringExtra("widget_kind") ?: "") }.getOrElse {
            when {
                providerName.endsWith("TimeWidgetProvider") -> WidgetKind.TIME
                providerName.endsWith("GeoWidgetProvider") -> WidgetKind.GEO
                else -> WidgetKind.TIMER
            }
        }
        if(setupKind==WidgetKind.TIME) {
            setContent { TimeWidgetSetup(widgetId,onDone={finishConfiguration()}) }
            return
        }
        if(setupKind==WidgetKind.GEO) {
            setContent { GeoWidgetSetup(widgetId,onDone={finishConfiguration()}) }
            return
        }
        // A timer widget has no persistent configuration screen. It is a
        // transient launcher whose only per-use setup is H/M/S plus GO.
        if(setupKind==WidgetKind.TIMER) {
            startActivity(Intent(this,WidgetTimerSetupActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,widgetId))
            finish()
            return
        }
        setContent {
            var quickMinutes by remember { mutableIntStateOf(5) }
            var quickIntensity by remember { mutableStateOf(AlarmIntensity.SERIOUS) }
            var quickName by remember { mutableStateOf("WIDGET TIMER") }
            var preciseSeconds by remember { mutableIntStateOf(5*60) }
            MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFFFF39B9))) {
                Column(Modifier.fillMaxSize().background(Color(0xFF160725)).padding(16.dp)
                    .verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("⚡ WIDGET CONFIGURATOR",style=MaterialTheme.typography.headlineSmall,color=Color.Yellow)
                    Text("Configure a widget-only one-shot. It will not create an app preset.")
                    Text("QUICK TIMER",color=Color.Cyan,fontWeight=FontWeight.Black)
                    SelectAllNameField(widgetId,quickName,"Timer name / message") { quickName=it.take(60) }
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        listOf(1,5,10,30).forEach { minutes ->
                            FilterChip(selected=quickMinutes==minutes,onClick={quickMinutes=minutes;preciseSeconds=minutes*60},label={Text("${minutes}m")},modifier=Modifier.weight(1f))
                        }
                    }
                    Text("PRECISE TIMER",color=Color.Cyan,fontWeight=FontWeight.Black)
                    Text("Roll days, hours, minutes and seconds, or use the quick buttons above.",color=Color.LightGray,fontSize=12.sp)
                    TimerDurationPickers(seconds=preciseSeconds,onChange={preciseSeconds=it})
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        AlarmIntensity.entries.forEach { intensity ->
                            FilterChip(selected=quickIntensity==intensity,onClick={quickIntensity=intensity},label={Text(intensity.name.take(5),fontSize=10.sp)},modifier=Modifier.weight(1f))
                        }
                    }
                    Button(onClick={
                        val sound=when(quickIntensity) {
                            AlarmIntensity.SUBTLE -> Triple(30,0,35)
                            AlarmIntensity.SERIOUS -> Triple(65,75,85)
                            AlarmIntensity.SKUNK -> Triple(95,95,100)
                        }
                        val precise=AlarmPreset(id="widget-$widgetId",name=quickName.ifBlank { "WIDGET TIMER" },type=TriggerType.TIMER,
                            mode=AlarmMode.ONE_SHOT,enabled=false,timerSeconds=preciseSeconds,
                            beepLevel=sound.first,ringLevel=sound.second,voiceLevel=sound.third,
                            screamLevel=if(quickIntensity==AlarmIntensity.SKUNK) 90 else if(quickIntensity==AlarmIntensity.SERIOUS) 35 else 0,
                            inverseSineLevel=if(quickIntensity==AlarmIntensity.SKUNK) 95 else if(quickIntensity==AlarmIntensity.SERIOUS) 25 else 0)
                        WidgetAlarmStore.put(this@WidgetSetupActivity,widgetId,precise)
                        WidgetAlarmStore.setKind(this@WidgetSetupActivity,widgetId,WidgetKind.TIMER)
                        WidgetAlarmStore.setPromptTimer(this@WidgetSetupActivity,widgetId,true)
                        WidgetProvider.update(this@WidgetSetupActivity,AppWidgetManager.getInstance(this@WidgetSetupActivity),widgetId)
                        finishConfiguration()
                    },modifier=Modifier.fillMaxWidth()) { Text("SAVE TIMER") }
                    Text("This timer belongs only to this widget and is never added to YOUR PRESETS.",color=Color.LightGray,fontSize=12.sp)
                }
            }
        }
    }
}

@Composable
private fun TimeWidgetSetup(widgetId:Int,onDone:()->Unit) {
    val context=LocalContext.current
    var name by remember { mutableStateOf("WIDGET TIME") }
    var hour by remember { mutableIntStateOf(7) }
    var minute by remember { mutableIntStateOf(30) }
    var daysMask by remember { mutableIntStateOf(127) }
    var schedule by remember { mutableStateOf(TimeWidgetSchedule.NEXT) }
    var soundProfile by remember { mutableStateOf(WidgetSoundProfile.RANDOM) }
    MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFFFF39B9))) {
        Column(Modifier.fillMaxSize().background(Color(0xFF160725)).padding(16.dp)
            .verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("⚡ TIME WIDGET",style=MaterialTheme.typography.headlineSmall,color=Color.Yellow)
            SelectAllNameField(widgetId,name,"Alarm name / message") { name=it.take(60) }
            Text("TIME",color=Color.Cyan,fontWeight=FontWeight.Black)
            Button(onClick={
                TimePickerDialog(context,{_,h,m -> hour=h;minute=m},hour,minute,true).show()
            },modifier=Modifier.fillMaxWidth()) { Text("%02d:%02d".format(hour,minute),fontSize=28.sp) }
            Text("SCHEDULE",color=Color.Cyan,fontWeight=FontWeight.Black)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterChip(selected=schedule==TimeWidgetSchedule.NEXT,onClick={schedule=TimeWidgetSchedule.NEXT},label={Text("NEXT TIME")},modifier=Modifier.weight(1f))
                FilterChip(selected=schedule==TimeWidgetSchedule.DAYS,onClick={schedule=TimeWidgetSchedule.DAYS},label={Text("DAYS")},modifier=Modifier.weight(1f))
            }
            if(schedule==TimeWidgetSchedule.NEXT) {
                Text("One shot: ring the next time this clock time occurs. No calendar date is needed.",color=Color.LightGray,fontSize=12.sp)
            } else {
                Text("Repeat weekly on:",color=Color.LightGray,fontSize=12.sp)
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    listOf("M","T","W","T","F","S","S").forEachIndexed { index,label ->
                        val bit=1 shl index
                        FilterChip(selected=daysMask and bit!=0,onClick={daysMask=daysMask xor bit},label={Text(label)},modifier=Modifier.weight(1f))
                    }
                }
            }
            WidgetSoundProfilePicker(soundProfile) { soundProfile=it }
            Button(onClick={
                val preset=AlarmPreset(id="widget-$widgetId",name=name.ifBlank { "WIDGET TIME" },type=TriggerType.TIME,
                    mode=if(schedule==TimeWidgetSchedule.DAYS) AlarmMode.REPEAT else AlarmMode.ONE_SHOT,
                    enabled=false,hour=hour,minute=minute,
                    daysMask=if(schedule==TimeWidgetSchedule.DAYS) daysMask.coerceAtLeast(1) else 127)
                    .withWidgetSound(soundProfile)
                WidgetAlarmStore.put(context,widgetId,preset)
                WidgetAlarmStore.setKind(context,widgetId,WidgetKind.TIME)
                WidgetAlarmStore.setPromptTimer(context,widgetId,false)
                WidgetProvider.update(context,AppWidgetManager.getInstance(context),widgetId)
                onDone()
            },modifier=Modifier.fillMaxWidth()) { Text("SAVE TIME WIDGET") }
        }
    }
}

@Composable
private fun GeoWidgetSetup(widgetId:Int,onDone:()->Unit) {
    val context=LocalContext.current
    var name by remember { mutableStateOf("WIDGET PLACE") }
    var point by remember { mutableStateOf(LatLon(52.0,-1.5)) }
    var radius by remember { mutableIntStateOf(1000) }
    var soundProfile by remember { mutableStateOf(WidgetSoundProfile.RANDOM) }
    LaunchedEffect(Unit) {
        if(ContextCompat.checkSelfPermission(context,android.Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context,android.Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED) {
            LocationServices.getFusedLocationProviderClient(context).lastLocation.addOnSuccessListener { location ->
                if(location!=null) point=LatLon(location.latitude,location.longitude)
            }
        }
    }
    MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFFFF39B9))) {
        Column(Modifier.fillMaxSize().background(Color(0xFF160725)).padding(16.dp)
            .verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("⚡ GEO WIDGET",style=MaterialTheme.typography.headlineSmall,color=Color.Yellow)
            SelectAllNameField(widgetId,name,"Alarm name / message") { name=it.take(60) }
            Text("Tap the map to choose the target.",color=Color.LightGray)
            OsmMap(selected=point,radius=radius,onSelect={point=it},gesturesEnabled=true,modifier=Modifier.fillMaxWidth().height(420.dp))
            Text("Zone radius: ${radius/1000.0} km",color=Color.Yellow,fontWeight=FontWeight.Bold)
            Slider(value=radius.toFloat(),onValueChange={radius=((it/50).roundToInt()*50).coerceIn(50,10000)},valueRange=50f..10000f)
            WidgetSoundProfilePicker(soundProfile) { soundProfile=it }
            Button(onClick={
                val preset=AlarmPreset(id="widget-$widgetId",name=name.ifBlank { "WIDGET PLACE" },type=TriggerType.PLACE,
                    mode=AlarmMode.ONE_SHOT,enabled=false,latitude=point.lat,longitude=point.lon,radiusMetres=radius)
                    .withWidgetSound(soundProfile)
                WidgetAlarmStore.put(context,widgetId,preset)
                WidgetAlarmStore.setKind(context,widgetId,WidgetKind.GEO)
                WidgetAlarmStore.setPromptTimer(context,widgetId,false)
                WidgetProvider.update(context,AppWidgetManager.getInstance(context),widgetId)
                onDone()
            },modifier=Modifier.fillMaxWidth()) { Text("SAVE GEO WIDGET") }
        }
    }
}

/** Per-use transient setup for the timer launcher widget. */
class WidgetTimerSetupActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID)
        val existing=WidgetAlarmStore.get(this,widgetId)
        setContent {
            var name by remember { mutableStateOf(existing?.takeIf { it.enabled }?.name ?: "") }
            var duration by remember { mutableIntStateOf(0) }
            var error by remember { mutableStateOf("") }
            var soundProfile by remember { mutableStateOf(WidgetSoundProfile.RANDOM) }
            MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFFFF39B9))) {
                Column(Modifier.fillMaxSize().background(Color(0xFF160725)).padding(20.dp)
                    .verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    Text("timer",style=MaterialTheme.typography.headlineLarge,color=Color.Yellow,fontWeight=FontWeight.Black)
                    SelectAllNameField(widgetId,name,"Name") { name=it.take(60) }
                    Text("Set a one-shot countdown.",color=Color.LightGray)
                    TimerDurationPickers(seconds=duration,onChange={duration=it})
                    WidgetSoundProfilePicker(soundProfile) { soundProfile=it }
                    if(error.isNotEmpty()) Text(error,color=Color.Red)
                    Spacer(Modifier.weight(1f))
                    Button(onClick={
                        if(duration<=0) error="Set a duration greater than zero."
                        else {
                            val transient=AlarmPreset(
                                id="widget-$widgetId",name=name.ifBlank { "timer" },type=TriggerType.TIMER,
                                mode=AlarmMode.ONE_SHOT,enabled=false,timerSeconds=duration,
                            ).withWidgetSound(soundProfile)
                            WidgetAlarmStore.put(this@WidgetTimerSetupActivity,widgetId,transient)
                            WidgetAlarmStore.setKind(this@WidgetTimerSetupActivity,widgetId,WidgetKind.TIMER)
                            WidgetAlarmStore.setPromptTimer(this@WidgetTimerSetupActivity,widgetId,false)
                            WidgetAlarmScheduler.start(this@WidgetTimerSetupActivity,widgetId,transient)
                            WidgetProvider.refreshAll(this@WidgetTimerSetupActivity)
                            finishAndRemoveTask()
                        }
                    },modifier=Modifier.fillMaxWidth().height(58.dp),colors=ButtonDefaults.buttonColors(containerColor=Color(0xFFFF39B9))) {
                        Text("GO",color=Color(0xFF160725),fontWeight=FontWeight.Black,fontSize=20.sp)
                    }
                    TextButton(onClick={finishAndRemoveTask()},modifier=Modifier.fillMaxWidth()) { Text("CANCEL",color=Color.Cyan) }
                }
            }
        }
    }
}

class WidgetPermissionActivity:ComponentActivity() {
    companion object { private const val REQUEST_LOCATION=7401 }
    private val permissionState=mutableIntStateOf(0)

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val fine=ContextCompat.checkSelfPermission(this,android.Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
            val background=GeofenceRegistrar.hasPermission(this)
            MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFFFF39B9))) {
                Column(Modifier.fillMaxSize().background(Color(0xFF160725)).padding(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    Text("GEO WIDGET",style=MaterialTheme.typography.headlineLarge,color=Color.Yellow,fontWeight=FontWeight.Black)
                    Text("Location access is needed to arm and monitor this geofence.",color=Color.LightGray)
                    Text(if(background) "Location access is ready." else if(fine) "Precise location is ready; background location is still required." else "Precise location permission is required.",color=if(background) Color(0xFF7AFF39) else Color.Cyan)
                    Button(onClick={requestLocationAccess(fine,background)},modifier=Modifier.fillMaxWidth()) {
                        Text(if(!fine) "REQUEST LOCATION" else "OPEN LOCATION SETTINGS",fontWeight=FontWeight.Black)
                    }
                    OutlinedButton(onClick={
                        WidgetProvider.refreshAll(this@WidgetPermissionActivity)
                        finishAndRemoveTask()
                    },modifier=Modifier.fillMaxWidth()) { Text("CLOSE",color=Color.Cyan) }
                }
            }
            permissionState.intValue
        }
    }

    private fun requestLocationAccess(fine:Boolean,background:Boolean) {
        if(!fine) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION),REQUEST_LOCATION)
        } else if(!background) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName")))
        } else {
            WidgetProvider.refreshAll(this)
            finishAndRemoveTask()
        }
    }

    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==REQUEST_LOCATION) {
            permissionState.intValue++
            GeofenceRegistrar.requestSync(this)
            WidgetProvider.refreshAll(this)
        }
    }

    override fun onResume() {
        super.onResume()
        permissionState.intValue++
        GeofenceRegistrar.requestSync(this)
        WidgetProvider.refreshAll(this)
    }
}
