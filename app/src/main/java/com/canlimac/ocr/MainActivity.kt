package com.canlimac.ocr
import android.os.Bundle
import android.net.Uri
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import kotlin.math.abs

class MainActivity : ComponentActivity() {
 private lateinit var web: WebView
 private val reader = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
 private var busy = false
 private val picker = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> if(uris.isNotEmpty() && !busy) scan(uris) }
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState)
  web=WebView(this); setContentView(web)
  web.settings.javaScriptEnabled=true; web.settings.domStorageEnabled=true
  web.settings.allowFileAccess=false; web.settings.allowContentAccess=false
  web.webViewClient=object: WebViewClient(){ override fun shouldOverrideUrlLoading(v:WebView, r:WebResourceRequest)=true }
  web.addJavascriptInterface(Bridge(),"AndroidOCR"); web.loadUrl("file:///android_asset/index.html")
 }
 inner class Bridge { @JavascriptInterface fun pickScreenshots(){ runOnUiThread { if(!busy) picker.launch("image/*") } } }
 private fun scan(uris:List<Uri>) {
  busy=true; web.evaluateJavascript("window.beginNativeOcr()",null)
  val out=JSONObject(); val conflicts=mutableSetOf<String>(); var failures=0
  fun next(i:Int){
   if(i==uris.size){ busy=false; out.put("warning", "Okunamayan görsel: $failures; çelişkili alan: ${conflicts.size}. Aynı maça ait olduğunu doğrulayın."); web.evaluateJavascript("window.applyNativeOcrJson(${JSONObject.quote(out.toString())})",null); return }
   val image=try{InputImage.fromFilePath(this,uris[i])}catch(e:Exception){failures++; next(i+1); return}
   reader.process(image).addOnSuccessListener { result ->
    val parsed=parse(result,image.width,image.height)
    for(key in parsed.keys()){ if(key in conflicts) continue; val value=parsed.get(key); if(out.has(key) && out.get(key)!=value){out.remove(key); conflicts.add(key)}else out.put(key,value) }
   }.addOnFailureListener { failures++ }.addOnCompleteListener { next(i+1) }
  }; next(0)
 }
 private fun parse(result:Text,w:Int,h:Int):JSONObject {
  val out=JSONObject(); val lines=result.textBlocks.flatMap{it.lines}.filter{ (it.boundingBox?.centerY() ?: 0)>h*0.035 }
  val header=lines.filter{(it.boundingBox?.centerY() ?: h)<h*0.40}
  val minutes=header.mapNotNull{Regex("""^\s*(\d{1,3})(?:\+\d{1,2})?['’′]\s*$""").matchEntire(it.text)?.groupValues?.get(1)?.toIntOrNull()}.filter{it in 0..130}.distinct()
  val scores=header.mapNotNull{ l -> val b=l.boundingBox ?: return@mapNotNull null; if(abs(b.centerX()-w/2)>w*.20) return@mapNotNull null; Regex("""^\s*(\d{1,2})\s*[-–]\s*(\d{1,2})\s*$""").matchEntire(l.text)?.let{it.groupValues[1].toInt() to it.groupValues[2].toInt()} }.distinct()
  if(minutes.size==1)out.put("minute",minutes[0]); if(scores.size==1 && minutes.size==1){out.put("homeScore",scores[0].first);out.put("awayScore",scores[0].second)}
  val elements=lines.flatMap{it.elements}; val number=Regex("""^%?\s*\d+(?:[.,]\d+)?\s*%?$""")
  for(l in lines){
   val t=l.text.lowercase(java.util.Locale("tr")); val key=when {
    (t.contains("duran top") && (t.contains("xg")||t.contains("beklenti"))) -> "setXg"
    t.contains("duran top") || t.contains("açık oyun") || t.contains("penaltı") -> continue
    t.contains("gol beklentisi") || t.trim()=="xg" -> "xg"
    t.contains("topla oynama") || t.contains("topa sahip") -> "poss"
    t.contains("isabetli şut") -> "sot"
    t.contains("toplam şut") -> "shots"
    t.contains("korner") -> "cor"
    t.contains("ceza sahası") && (t.contains("buluş")||t.contains("dokun")) -> "box"
    else -> continue
   }; val b=l.boundingBox ?: continue
   val candidates=elements.filter{ e -> val r=e.boundingBox; r!=null && abs(r.centerY()-b.centerY())<=maxOf(b.height(),r.height())*.75 && number.matches(e.text.trim()) }
   fun side(left:Boolean):Double? { val es=candidates.filter{e-> val x=e.boundingBox!!.centerX(); if(left)x<w*.28 else x>w*.72 }; if(es.size!=1)return null; return es[0].text.replace("%","").trim().replace(',','.').toDoubleOrNull() }
   val x=side(true) ?: continue; val y=side(false) ?: continue
   if(key=="poss" && (x>100||y>100||abs(x+y-100)>2))continue
   if(key !in listOf("xg","setXg") && (x%1!=0.0||y%1!=0.0))continue
   out.put(key+"H",x);out.put(key+"A",y)
  }; return out
 }
 override fun onDestroy(){reader.close(); super.onDestroy()}
}