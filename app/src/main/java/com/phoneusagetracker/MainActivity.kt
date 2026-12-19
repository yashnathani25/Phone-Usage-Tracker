package com.phoneusagetracker

import android.app.AppOpsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.*

data class AppUsage(val name:String,val packageName:String,val millis:Long)
data class CallStats(val incoming:Long=0,val outgoing:Long=0,val missed:Long=0,val seconds:Long=0)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) { super.onCreate(savedInstanceState); setContent { Tracker(this) } }
    override fun onResume(){ super.onResume() }
}

@Composable
fun Tracker(ctx:Context) {
    var refresh by remember { mutableIntStateOf(0) }
    var period by remember { mutableStateOf("Today") }
    val hasAccess = remember(refresh) { hasUsageAccess(ctx) }
    val apps = remember(refresh,period,hasAccess) { if(hasAccess) loadUsage(ctx,period) else emptyList() }
    val calls = remember(refresh) { readCalls(ctx) }
    val total = apps.sumOf { it.millis }
    val days = remember(period) { periodDays(period) }
    val avg = if(days>0) total/days else 0L
    MaterialTheme {
        Scaffold { pad ->
            LazyColumn(Modifier.fillMaxSize().padding(pad).padding(18.dp), verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item { Text("Phone Usage Tracker", style=MaterialTheme.typography.headlineMedium) }
                item { Text("Understand your time. Live more intentionally.", style=MaterialTheme.typography.bodyMedium) }
                item {
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        listOf("Today","Week","Month","Year","All time").forEach { p ->
                            FilterChip(selected=period==p,onClick={period=p},label={Text(p)})
                        }
                    }
                }
                item { Card { Column(Modifier.padding(18.dp)) {
                    Text("Total screen & app usage")
                    Text(formatTime(total),style=MaterialTheme.typography.headlineLarge)
                    Text("Average per calendar day: ${formatTime(avg)}")
                } } }
                item { Text("App usage",style=MaterialTheme.typography.titleLarge) }
                if(!hasAccess) item {
                    Card { Column(Modifier.padding(16.dp)) {
                        Text("Usage access is needed to read app screen time.")
                        Button(onClick={ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}) { Text("Grant usage access") }
                    } }
                }
                items(apps) { app ->
                    Card { Row(Modifier.fillMaxWidth().padding(14.dp),horizontalArrangement=Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) { Text(app.name); Text(app.packageName,style=MaterialTheme.typography.bodySmall) }
                        Text(formatTime(app.millis))
                    } }
                }
                item { Divider(); Text("Calls",style=MaterialTheme.typography.titleLarge) }
                item { Card { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text("Call duration is reported separately from app usage.")
                    Text("Incoming: ${calls.incoming}   Outgoing: ${calls.outgoing}")
                    Text("Missed: ${calls.missed}")
                    Text("Total talk time: ${formatTime(calls.seconds*1000)}")
                    Text("Call-log permission is required for complete call statistics.",style=MaterialTheme.typography.bodySmall)
                } } }
                item { Text("Averages use calendar days in the selected period from the first day this app records data. Historical days before tracking starts are not counted.",style=MaterialTheme.typography.bodySmall) }
                item { OutlinedButton(onClick={refresh++}) { Text("Refresh statistics") } }
            }
        }
    }
}

fun hasUsageAccess(ctx:Context):Boolean {
    val ops=ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,android.os.Process.myUid(),ctx.packageName)==AppOpsManager.MODE_ALLOWED
}
fun periodDays(p:String):Long { val c=Calendar.getInstance(); return when(p) {
    "Today"->1L
    "Week"->7L
    "Month"->c.get(Calendar.DAY_OF_MONTH).toLong()
    "Year"->c.get(Calendar.DAY_OF_YEAR).toLong()
    else->maxOf(1,((System.currentTimeMillis()-TrackingPrefs.start(ctxHolder))/86400000L+1))
} }
private lateinit var ctxHolder:Context
fun loadUsage(ctx:Context,p:String):List<AppUsage> {
    ctxHolder=ctx
    val now=System.currentTimeMillis(); val cal=Calendar.getInstance()
    when(p) {
        "Today"->cal.set(Calendar.HOUR_OF_DAY,0).also { cal.set(Calendar.MINUTE,0);cal.set(Calendar.SECOND,0);cal.set(Calendar.MILLISECOND,0) }
        "Week"->cal.add(Calendar.DAY_OF_YEAR,-6)
        "Month"->cal.set(Calendar.DAY_OF_MONTH,1)
        "Year"->cal.set(Calendar.DAY_OF_YEAR,1)
        else->cal.timeInMillis=TrackingPrefs.start(ctx)
    }
    val start=cal.timeInMillis
    val usm=ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    val map=usm.queryAndAggregateUsageStats(start,now) ?: return emptyList()
    val pm=ctx.packageManager
    return map.values.filter { it.totalTimeInForeground>0 && it.packageName!=ctx.packageName }
        .map { s -> AppUsage(runCatching{pm.getApplicationLabel(pm.getApplicationInfo(s.packageName,0)).toString()}.getOrDefault(s.packageName),s.packageName,s.totalTimeInForeground) }
        .sortedByDescending { it.millis }
}
fun readCalls(ctx:Context):CallStats {
    if(androidx.core.content.ContextCompat.checkSelfPermission(ctx,android.Manifest.permission.READ_CALL_LOG)!=android.content.pm.PackageManager.PERMISSION_GRANTED) return CallStats()
    var incoming=0L; var outgoing=0L; var missed=0L; var seconds=0L
    runCatching {
        ctx.contentResolver.query(CallLog.Calls.CONTENT_URI,arrayOf(CallLog.Calls.TYPE,CallLog.Calls.DURATION),null,null,CallLog.Calls.DATE+" DESC")?.use { c ->
            while(c.moveToNext()) {
                when(c.getInt(0)) {
                    CallLog.Calls.INCOMING_TYPE->{incoming++;seconds+=c.getLong(1)}
                    CallLog.Calls.OUTGOING_TYPE->{outgoing++;seconds+=c.getLong(1)}
                    CallLog.Calls.MISSED_TYPE,CallLog.Calls.REJECTED_TYPE->{missed++}
                }
            }
        }
    }
    return CallStats(incoming,outgoing,missed,seconds)
}
fun formatTime(ms:Long):String { val s=ms/1000; val h=s/3600; val m=(s%3600)/60; return if(h>0) "${h}h ${m}m" else if(m>0) "${m}m ${s%60}s" else "${s}s" }
object TrackingPrefs { fun start(ctx:Context):Long { val p=ctx.getSharedPreferences("tracker",0); val old=p.getLong("start",0); if(old>0)return old; val now=Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY,0);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0) }.timeInMillis;p.edit().putLong("start",now).apply();return now } }
