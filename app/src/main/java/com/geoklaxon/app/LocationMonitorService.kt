package com.geoklaxon.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.location.Location
import android.net.Uri
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Keeps armed location alarms visible and live while the screen is locked. */
class LocationMonitorService : Service() {
    companion object {
        private const val CHANNEL="geo_klaxon_location"
        private const val NOTIFICATION=8031
        private const val START="com.geoklaxon.START_LOCATION_MONITOR"
        private const val STOP="com.geoklaxon.STOP_LOCATION_MONITOR"
        private const val TOGGLE="com.geoklaxon.TOGGLE_LOCATION_ALARM"
        private const val EXTRA_ID="preset_id"

        fun sync(context:Context) {
            val c=context.applicationContext
            val presets=AlarmStore(c).list()
            val widgetIds=WidgetProvider.allWidgetIds(c)
            val hasLocationAlarms=presets.any { it.enabled && (it.type==TriggerType.PLACE || it.type==TriggerType.BOTH) } ||
                widgetIds.any { WidgetAlarmStore.get(c,it)?.let { p -> p.enabled && !p.timerPaused && (p.type==TriggerType.PLACE || p.type==TriggerType.BOTH) }==true }
            val hasPermission=ContextCompat.checkSelfPermission(c,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(c,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
            val backgroundReady=GeofenceRegistrar.hasPermission(c)
            if(hasLocationAlarms && hasPermission && backgroundReady) {
                runCatching {
                    ContextCompat.startForegroundService(c,Intent(c,LocationMonitorService::class.java).apply { action=START })
                }.onFailure { AlarmStore(c).setMonitorStatus("Live location service blocked: ${it.javaClass.simpleName}") }
            } else {
                c.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
                c.stopService(Intent(c,LocationMonitorService::class.java).apply { action=STOP })
            }
        }
    }

    private val client by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var callback:LocationCallback?=null
    private var lastLocation:Location?=null
    private var requestIntervalMillis:Long?=null
    private var notificationTargetId:String?=null

    override fun onBind(intent:Intent?):IBinder?=null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL,"GeoKlaxon live location",NotificationManager.IMPORTANCE_LOW).apply {
                description="Live distance updates for armed location alarms"
                lockscreenVisibility=Notification.VISIBILITY_PUBLIC
            })
    }

    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action==STOP) {
            stopMonitoring()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if(intent?.action==TOGGLE) {
            val id=intent.getStringExtra(EXTRA_ID)
            if (id?.startsWith("widget-")==true) {
                val widgetId=id.removePrefix("widget-").toIntOrNull()
                val widgetPreset=widgetId?.let { WidgetAlarmStore.get(this,it) }
                if (widgetId!=null && widgetPreset!=null) {
                    notificationTargetId=widgetPreset.id
                    WidgetAlarmScheduler.toggle(this,widgetId,widgetPreset)
                }
            } else {
                val store=AlarmStore(this)
                store.get(id ?: "")?.let { preset ->
                    store.put(preset.copy(enabled=!preset.enabled))
                    notificationTargetId=preset.id
                    AlarmCoordinator.changed(this,preset.id)
                }
            }
        }
        val configured=AlarmStore(this).list().filter { it.enabled && (it.type==TriggerType.PLACE || it.type==TriggerType.BOTH) }
        val widgetIds=WidgetProvider.allWidgetIds(this)
        val widgetConfigured=mutableListOf<AlarmPreset>()
        for(widgetId in widgetIds) {
            val alarm=WidgetAlarmStore.get(this,widgetId)
            if(alarm!=null && alarm.enabled && !alarm.timerPaused && (alarm.type==TriggerType.PLACE || alarm.type==TriggerType.BOTH)) widgetConfigured.add(alarm)
        }
        if(configured.isEmpty() && widgetConfigured.isEmpty()) {
            getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
            stopSelf();return START_NOT_STICKY
        }
        startForeground(NOTIFICATION,notification(lastLocation))
        startMonitoring(desiredInterval(lastLocation))
        return START_STICKY
    }

    private fun startMonitoring(intervalMillis:Long) {
        if(callback!=null && requestIntervalMillis==intervalMillis) return
        if(callback!=null) stopMonitoring()
        if(ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED) return
        val request=LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY,intervalMillis)
            .setMinUpdateIntervalMillis(if(intervalMillis<=15_000L) 10_000L else intervalMillis)
            .setWaitForAccurateLocation(false)
            .build()
        val newCallback=object:LocationCallback() {
            override fun onLocationResult(result:LocationResult) {
                lastLocation=result.lastLocation
                val nextInterval=desiredInterval(lastLocation)
                if(nextInterval!=requestIntervalMillis) startMonitoring(nextInterval)
                WidgetProvider.refreshAll(this@LocationMonitorService)
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION,notification(lastLocation))
            }
        }
        callback=newCallback
        requestIntervalMillis=intervalMillis
        runCatching { client.requestLocationUpdates(request,newCallback,mainLooper) }
            .onFailure {
                callback=null
                AlarmStore(this).setMonitorStatus("Live location failed: ${it.javaClass.simpleName}")
            }
    }

    private fun stopMonitoring() {
        callback?.let { client.removeLocationUpdates(it) }
        callback=null
        requestIntervalMillis=null
    }

    private fun desiredInterval(location:Location?):Long {
        if(location==null) return 5*60_000L
        val active=AlarmStore(this).list().filter {
            it.enabled && (it.type==TriggerType.PLACE || it.type==TriggerType.BOTH)
        }
        val widgetIds=WidgetProvider.allWidgetIds(this)
        val widgetActive=mutableListOf<AlarmPreset>()
        for(widgetId in widgetIds) {
            val alarm=WidgetAlarmStore.get(this,widgetId)
            if(alarm!=null && alarm.enabled && (alarm.type==TriggerType.PLACE || alarm.type==TriggerType.BOTH)) widgetActive.add(alarm)
        }
        val allActive=active+widgetActive
        val nearest=allActive.minOfOrNull {
            (GeoMath.metresBetween(LatLon(location.latitude,location.longitude),LatLon(it.latitude,it.longitude))-it.radiusMetres)
                .coerceAtLeast(0.0)
        } ?: return 5*60_000L
        return when {
            nearest<=5_000.0 -> 15_000L
            nearest<=20_000.0 -> 60_000L
            else -> 5*60_000L
        }
    }

    private fun notification(location:Location?):Notification {
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val configured=AlarmStore(this).list().filter { it.enabled && (it.type==TriggerType.PLACE || it.type==TriggerType.BOTH) }
        val widgetIds=WidgetProvider.allWidgetIds(this)
        val widgetLocations=mutableListOf<AlarmPreset>()
        for(widgetId in widgetIds) {
            val alarm=WidgetAlarmStore.get(this,widgetId)
            if(alarm!=null && alarm.enabled && !alarm.timerPaused && (alarm.type==TriggerType.PLACE || alarm.type==TriggerType.BOTH)) widgetLocations.add(alarm)
        }
        val activeLocations=configured+widgetLocations
        val target=notificationTargetId?.let { id -> configured.firstOrNull { it.id==id } }
            ?: notificationTargetId?.let { id -> widgetLocations.firstOrNull { it.id==id } }
            ?: activeLocations.firstOrNull()
        val nearest=if(location==null) null else activeLocations.minByOrNull {
            GeoMath.metresBetween(LatLon(location.latitude,location.longitude),LatLon(it.latitude,it.longitude))
        }
        val locationStatus=when {
            activeLocations.isEmpty()->null
            location==null->"Waiting for GPS fix"
            nearest==null->"Location monitoring active"
            else->{
                val metres=GeoMath.metresBetween(LatLon(location.latitude,location.longitude),LatLon(nearest.latitude,nearest.longitude))
                if(metres<=nearest.radiusMetres) "Inside ${nearest.name} hotzone"
                else "${nearest.name}: ${formatDistance((metres-nearest.radiusMetres).coerceAtLeast(0.0))} to zone"
            }
        }
        val distance=locationStatus ?: "No active location alarms"
        val updated=location?.let { "GPS updated ${SimpleDateFormat("HH:mm:ss",Locale.getDefault()).format(Date(it.time))}" } ?: "GPS update pending"
        val detail=listOf(distance,updated).joinToString("\n")
        val toggle=PendingIntent.getService(this, target?.id?.hashCode() ?: 0,
            Intent(this,LocationMonitorService::class.java).apply {
                action=TOGGLE
                putExtra(EXTRA_ID,target?.id)
                data=Uri.parse("geoklaxon://toggle/${target?.id ?: "none"}")
            },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this,CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(target?.name ?: "GeoKlaxon")
            .setContentText(distance)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .apply { if(target!=null) addAction(0,"DISARM",toggle) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun formatDistance(metres:Double):String = if(metres>=1000) "%.1f km".format(Locale.getDefault(),metres/1000.0)
    else "${metres.roundToInt()} m"

    override fun onDestroy() {
        stopMonitoring()
        super.onDestroy()
    }
}
