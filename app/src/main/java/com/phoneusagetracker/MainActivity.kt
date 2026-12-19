package com.phoneusagetracker

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import android.Manifest
import android.content.pm.PackageManager
import java.text.SimpleDateFormat
import java.util.*

data class AppUsage(val name:String,val packageName:String,val millis:Long)
data class CallStats(val incoming:Long=0,val outgoing:Long=0,val missed:Long=0,val seconds:Long=0)
data class DayTotal(val day:String,val millis:Long,val unlocks:Int)

class MainActivity:ComponentActivity(){
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);setContent{PhoneUsageApp()}}
}

object Store {
 private lateinit var helper:TrackerDb
 fun init(c:Context){if(!::helper.isInitialized)helper=TrackerDb(c.applicationContext)}
 fun db()=helper
}
class TrackerDb(c:Context):android.database.sqlite.SQLiteOpenHelper(c,"phone_usage_tracker.db",null,1){
 override fun onCreate(db:android.database.sqlite.SQLiteDatabase){
  db.execSQL("CREATE TABLE days(day TEXT PRIMARY KEY, total INTEGER NOT NULL, unlocks INTEGER NOT NULL)")
  db.execSQL("CREATE TABLE apps(day TEXT NOT NULL, package TEXT NOT NULL, name TEXT NOT NULL, millis INTEGER NOT NULL, PRIMARY KEY(day,package))")
 }
 override fun onUpgrade(db:android.database.sqlite.SQLiteDatabase,old:Int,now:Int){}
 fun save(day:String,apps:List<AppUsage>,unlocks:Int){
  val d=writableDatabase
  d.beginTransaction()
  try{
   val total=apps.sumOf{it.millis}
   d.execSQL("INSERT OR REPLACE INTO days(day,total,unlocks) VALUES(?,?,?)",arrayOf(day,total,unlocks))
   d.delete("apps","day=?",arrayOf(day))
   apps.forEach{d.execSQL("INSERT OR REPLACE INTO apps(day,package,name,millis) VALUES(?,?,?,?)",arrayOf(day,it.packageName,it.name,it.millis))}
   d.setTransactionSuccessful()
  }finally{d.endTransaction()}
 }
 fun days(from:String,to:String):List<DayTotal>{
  val out= mutableListOf<DayTotal>()
  readableDatabase.rawQuery("SELECT day,total,unlocks FROM days WHERE day>=? AND day<=? ORDER BY day", arrayOf(from,to)).use{while(it.moveToNext())out+=DayTotal(it.getString(0),it.getLong(1),it.getInt(2))}
  return out
 }
 fun apps(from:String,to:String):List<AppUsage>{
  val out= mutableListOf<AppUsage>()
  readableDatabase.rawQuery("SELECT package,name,SUM(millis) FROM apps WHERE day>=? AND day<=? GROUP BY package,name ORDER BY SUM(millis) DESC",arrayOf(from,to)).use{while(it.moveToNext())out+=AppUsage(it.getString(1),it.getString(0),it.getLong(2))}
  return out
 }
 fun appDays(pkg:String,from:String,to:String):List<Pair<String,Long>>{
  val out= mutableListOf<Pair<String,Long>>()
  readableDatabase.rawQuery("SELECT day,millis FROM apps WHERE package=? AND day>=? AND day<=? ORDER BY day",arrayOf(pkg,from,to)).use{while(it.moveToNext())out+=it.getString(0) to it.getLong(1)}
  return out
 }
}
private fun dayStart(ms:Long):Long=Calendar.getInstance().apply{timeInMillis=ms;set(Calendar.HOUR_OF_DAY,0);set(Calendar.MINUTE,0);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)}.timeInMillis
private fun dayKey(ms:Long)=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date(ms))
private fun parseDay(s:String)=SimpleDateFormat("yyyy-MM-dd",Locale.US).parse(s)?.time?:0L
private fun plusDays(ms:Long,n:Int)=Calendar.getInstance().apply{timeInMillis=ms;add(Calendar.DAY_OF_YEAR,n)}.timeInMillis
private fun periodRange(p:String,start:Long):Pair<Long,Long>{
 val today=dayStart(System.currentTimeMillis());val c=Calendar.getInstance().apply{timeInMillis=today}
 when(p){"Today"->{};"Week"->c.add(Calendar.DAY_OF_YEAR,-6);"Month"->c.set(Calendar.DAY_OF_MONTH,1);"Year"->c.set(Calendar.DAY_OF_YEAR,1);else->return start to today}
 return maxOf(start,c.timeInMillis) to today
}
private fun fmt(ms:Long):String{val s=ms/1000;val h=s/3600;val m=s%3600/60;return if(h>0)"${h}h ${m}m" else if(m>0)"${m}m ${s%60}s" else "${s}s"}
private fun hasUsage(c:Context):Boolean{val a=c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager;return a.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,android.os.Process.myUid(),c.packageName)==AppOpsManager.MODE_ALLOWED}
private fun trackingStart(c:Context):Long{val p=c.getSharedPreferences("tracker",0);val old=p.getLong("start",0);if(old>0)return old;val now=dayStart(System.currentTimeMillis());p.edit().putLong("start",now).apply();return now}
private fun dialer(pkg:String)=listOf("dialer","incallui","telephony","phone").any{pkg.lowercase(Locale.ROOT).contains(it)}
private fun usageForDay(c:Context,from:Long,to:Long):List<AppUsage>{
 val us=c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
 val data=us.queryAndAggregateUsageStats(from,to)?:return emptyList()
 return data.values.filter{it.totalTimeInForeground>0 && it.packageName!=c.packageName && !dialer(it.packageName)}
  .map{val label=runCatching{c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(it.packageName,0)).toString()}.getOrDefault(it.packageName);AppUsage(label,it.packageName,it.totalTimeInForeground)}
}
private fun unlocks(c:Context,from:Long,to:Long):Int{
 val us=c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
 val events=us.queryEvents(from,to);val e=UsageEvents.Event();var n=0
 while(events.hasNextEvent()){events.getNextEvent(e);if(e.eventType==UsageEvents.Event.KEYGUARD_HIDDEN)n++}
 return n
}
private fun sync(c:Context,start:Long){
 val today=dayStart(System.currentTimeMillis());var d=maxOf(start,dayStart(plusDays(today,-29)))
 while(d<=today){val end=minOf(plusDays(d,1),System.currentTimeMillis());Store.db().save(dayKey(d),usageForDay(c,d,end),unlocks(c,d,end));d=plusDays(d,1)}
}
private fun calls(c:Context,from:Long,to:Long):CallStats{
 if(ContextCompat.checkSelfPermission(c,Manifest.permission.READ_CALL_LOG)!=PackageManager.PERMISSION_GRANTED)return CallStats()
 var incoming=0L;var outgoing=0L;var missed=0L;var secs=0L
 runCatching{c.contentResolver.query(CallLog.Calls.CONTENT_URI,arrayOf(CallLog.Calls.TYPE,CallLog.Calls.DURATION),"${CallLog.Calls.DATE}>=? AND ${CallLog.Calls.DATE}<?",arrayOf(from.toString(),to.toString()),null)?.use{cur->while(cur.moveToNext())when(cur.getInt(0)){
  CallLog.Calls.INCOMING_TYPE->{incoming++;secs+=cur.getLong(1)}
  CallLog.Calls.OUTGOING_TYPE->{outgoing++;secs+=cur.getLong(1)}
  CallLog.Calls.MISSED_TYPE,CallLog.Calls.REJECTED_TYPE->{missed++}
 }}}}
 return CallStats(incoming,outgoing,missed,secs)
}
private fun exportCsv(c:Context,from:String,to:String):Uri?{
 val rows=Store.db().days(from,to);val text=buildString{
 append("Date,Total usage,Unlocks\n")
 rows.forEach{append("${it.day},${it.millis},${it.unlocks}\n")}
 append("Average per tracked day,${if(rows.isNotEmpty()) rows.sumOf{it.millis}/rows.size else 0},${if(rows.isNotEmpty()) rows.sumOf{it.unlocks}/rows.size else 0}\n")
 append("\nApp usage by day\nDate,App,Package,Usage\n")
 rows.forEach{r->Store.db().apps(r.day,r.day).forEach{val safeName=it.name.replace(","," ").replace("\"","");append("${r.day},${safeName},${it.packageName},${it.millis}\n")}}
 }
 val f=java.io.File(c.cacheDir,"phone-usage-${from}-to-${to}.csv");f.writeText(text)
 return androidx.core.content.FileProvider.getUriForFile(c,c.packageName+".provider",f)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun PhoneUsageApp(){
 val c= LocalContext.current;Store.init(c)
 var refresh by remember{mutableIntStateOf(0)}
 var period by remember{mutableStateOf("Today")}
 var selected by remember{mutableStateOf<AppUsage?>(null)}
 var callGranted by remember{mutableStateOf(ContextCompat.checkSelfPermission(c,Manifest.permission.READ_CALL_LOG)==PackageManager.PERMISSION_GRANTED)}
 val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){callGranted=it;refresh++}
 val access=hasUsage(c);val start=trackingStart(c);remember(access,refresh){if(access)sync(c,start);true}
 val range=periodRange(period,start);val fromKey=dayKey(range.first);val toKey=dayKey(range.second)
 val daily=Store.db().days(fromKey,toKey)
 val trackedDays=maxOf(1,daily.size.toLong())
 val total=daily.sumOf{it.millis};val avg=total/trackedDays
 val apps=Store.db().apps(fromKey,toKey)
 val callStats=calls(c,range.first,plusDays(range.second,1))
 MaterialTheme(colorScheme=darkColorScheme()){
 Scaffold(topBar={TopAppBar(title={Text(if(selected==null)"Phone Usage Tracker" else selected!!.name)},navigationIcon={if(selected!=null)TextButton(onClick={selected=null}){Text("Back")}})}){padding->
 LazyColumn(Modifier.fillMaxSize().padding(padding).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
 if(selected==null){
 item{Text("Your time, made visible.",style=MaterialTheme.typography.bodyMedium)}
 item{Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){listOf("Today","Week","Month","Year","All time").forEach{FilterChip(selected=period==it,onClick={period=it},label={Text(it)})}}}
 item{Card{Column(Modifier.padding(18.dp)){Text("Total app usage");Text(fmt(total),style=MaterialTheme.typography.headlineLarge);Text("Average per tracked calendar day: ${fmt(avg)}");Text("${daily.size} tracked days in this period",style=MaterialTheme.typography.bodySmall);if(period=="Year"||period=="All time")Text("Equivalent to ${String.format(Locale.US,"%.1f",total.toDouble()/86400000.0)} full days",style=MaterialTheme.typography.bodySmall)}}}
 item{Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){StatCard("Unlocks",daily.sumOf{it.unlocks.toLong()}.toString(),Modifier.weight(1f));StatCard("Daily average",String.format(Locale.US,"%.1f",daily.sumOf{it.unlocks}.toDouble()/trackedDays),Modifier.weight(1f))}}
 item{Text("App usage",style=MaterialTheme.typography.titleLarge)}
 if(!access)item{Card{Column(Modifier.padding(16.dp)){Text("Enable Usage Access in Android settings to read app activity.");Button(onClick={c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}){Text("Grant usage access")}}}}
 items(apps){app->Card(Modifier.fillMaxWidth().clickable{selected=app}){Column(Modifier.padding(14.dp)){Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(app.name,modifier=Modifier.weight(1f));Text(fmt(app.millis))};LinearProgressIndicator(progress={if(total>0)app.millis.toFloat()/total else 0f},modifier=Modifier.fillMaxWidth())}}}
 item{Text("Calls (separate from app usage)",style=MaterialTheme.typography.titleLarge)}
 item{Card{Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){Text("Incoming: ${callStats.incoming}");Text("Outgoing: ${callStats.outgoing}");Text("Missed / rejected: ${callStats.missed}");Text("Talk time: ${fmt(callStats.seconds*1000)}");if(!callGranted)Button(onClick={permission.launch(Manifest.permission.READ_CALL_LOG)}){Text("Allow call statistics")}}}}
 item{Text("Phone/Dialer apps are excluded from the app list to avoid counting call-screen time as ordinary app activity. Android does not expose a reliable per-call foreground split on every device.",style=MaterialTheme.typography.bodySmall)}
 item{Button(onClick={refresh++}){Text("Refresh statistics")}}
 item{OutlinedButton(onClick={runCatching{val uri=exportCsv(c,fromKey,toKey);if(uri!=null)c.startActivity(Intent(Intent.ACTION_SEND).apply{type="text/csv";putExtra(Intent.EXTRA_STREAM,uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)})}.onFailure{}.isSuccess}){Text("Export CSV")}}
 }else{
 val detail=Store.db().appDays(selected!!.packageName,fromKey,toKey);val appTotal=detail.sumOf{it.second}
 item{Card{Column(Modifier.padding(18.dp)){Text("Usage in selected period");Text(fmt(appTotal),style=MaterialTheme.typography.headlineLarge);Text("Average per calendar day: ${fmt(appTotal/trackedDays)}")}}}
 item{Text("Daily history",style=MaterialTheme.typography.titleLarge)}
 items(detail){row->Row(Modifier.fillMaxWidth().padding(10.dp),horizontalArrangement=Arrangement.SpaceBetween){Text(row.first);Text(fmt(row.second))}}
 }
 }
 }
 }
}
@Composable private fun StatCard(label:String,value:String,modifier:Modifier){Card(modifier){Column(Modifier.padding(14.dp)){Text(label,style=MaterialTheme.typography.bodySmall);Text(value,style=MaterialTheme.typography.titleLarge)}}}
