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
  val out=JSONObject(); val conflicts=mutableSetOf<String>(); var failures=0; val diagnostics=mutableListOf<String>()
  fun next(i:Int){
   if(i==uris.size){ busy=false; out.put("diagnostics",diagnostics.joinToString("\n")); out.put("warning", "Okunamayan görsel: $failures; çelişkili alan: ${conflicts.size}. Aynı maça ait olduğunu doğrulayın."); web.evaluateJavascript("window.applyNativeOcrJson(${JSONObject.quote(out.toString())})",null); return }
   val image=try{InputImage.fromFilePath(this,uris[i])}catch(e:Exception){failures++; next(i+1); return}
   reader.process(image).addOnSuccessListener { result ->
    diagnostics.add(result.textBlocks.flatMap{it.lines}.joinToString("\n"){l-> "${l.boundingBox}: ${l.text}"}); val parsed=parse(result,image.width,image.height)
    for(key in parsed.keys()){ if(key in conflicts) continue; val value=parsed.get(key); if(out.has(key) && out.get(key)!=value){out.remove(key); conflicts.add(key)}else out.put(key,value) }
   }.addOnFailureListener { failures++ }.addOnCompleteListener { next(i+1) }
  }; next(0)
 }
 private fun parse(result:Text,w:Int,h:Int):JSONObject {
  val out=JSONObject(); val lines=result.textBlocks.flatMap{it.lines}.filter{ (it.boundingBox?.centerY() ?: 0)>h*0.035 }
  val header=lines.filter{(it.boundingBox?.centerY() ?: h) in (h*.075).toInt()..(h*.24).toInt()}
  fun norm(s:String)=java.text.Normalizer.normalize(s.lowercase(java.util.Locale.ROOT),java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"),"").replace('ı','i')
  val central=header.filter{abs((it.boundingBox?.centerX() ?: 0)-w/2)<w*.20}
  val minutes=central.mapNotNull{l-> val t=norm(l.text).replace(Regex("""\b[5s][uü][t7]\b"""),"sut").trim(); when {t in listOf("iy","i y","devre arasi","ilk yari") -> 45; else -> Regex("""^(\d{1,3})(?:\+\d{1,2})?['’′]$""").matchEntire(t)?.groupValues?.get(1)?.toIntOrNull()}}.filter{it in 0..130}.distinct()
  val scores=central.mapNotNull{l->Regex("""^\s*(\d{1,2})\s*[-–—]\s*(\d{1,2})\s*$""").matchEntire(l.text)?.let{Triple(it.groupValues[1].toInt(),it.groupValues[2].toInt(),l.boundingBox!!.centerY())}}
  val score=scores.distinctBy{it.first to it.second}.singleOrNull()
  if(minutes.size==1)out.put("minute",minutes[0])
  if(score!=null){
   out.put("homeScore",score.first);out.put("awayScore",score.second)
   for(left in listOf(true,false)){
    val names=header.filter{l->val b=l.boundingBox ?: return@filter false; abs(b.centerY()-score.third)<h*.027 && (if(left)b.centerX()<w*.32 else b.centerX()>w*.68) && l.text.any{it.isLetter()} && l.text==l.text.uppercase(java.util.Locale.ROOT)}
    if(names.size==1)out.put(if(left)"homeTeam" else "awayTeam",names[0].text)
   }
  }
  val elements=lines.flatMap{it.elements}; val number=Regex("""^%?\s*\d+(?:[.,]\d+)?\s*%?$""")
  for(l in lines){
   val t=norm(l.text).replace(Regex("""\b[5s][uü][t7]\b"""),"sut"); val key=when {
    (t.contains("duran top") && (t.contains("xg")||t.contains("beklenti"))) -> "setXg"
    t.contains("duran top") || t.contains("acik oyun") || t.contains("penaltı") -> continue
    t.contains("gol beklentisi") || t.trim()=="xg" -> "xg"
    t.contains("topla oynama") || t.contains("topa sahip") -> "poss"
    Regex("""\b[i1l]?sabetli\b""").containsMatchIn(t) && !t.contains("isabetsiz") -> "sot"
    Regex("""\btoplam\b""").containsMatchIn(t) && (t.contains("sut") || t.trim().split(Regex("\\s+")).size<=4) -> "shots"
    t.contains("korner") -> "cor"
    t.contains("ceza sahasi") && (t.contains("bulus")||t.contains("dokun")) -> "box"
    else -> continue
   }; val b=l.boundingBox ?: continue
   val candidates=elements.filter{ e -> val r=e.boundingBox; r!=null && abs(r.centerY()-b.centerY())<=maxOf(b.height(),r.height())*1.15 && number.matches(e.text.trim()) }
   fun side(left:Boolean):Double? { val es=candidates.filter{e-> val x=e.boundingBox!!.centerX(); if(left)x<w*.28 else x>w*.72 }; val sorted=es.sortedBy{abs(it.boundingBox!!.centerY()-b.centerY())}; if(sorted.isEmpty())return null; if(sorted.size>1 && abs(sorted[0].boundingBox!!.centerY()-b.centerY())==abs(sorted[1].boundingBox!!.centerY()-b.centerY()))return null; return sorted[0].text.replace("%","").trim().replace(',','.').toDoubleOrNull() }
   val x=side(true) ?: continue; val y=side(false) ?: continue
   if(key=="poss" && (x>100||y>100||abs(x+y-100)>2))continue
   if(key !in listOf("xg","setXg") && (x%1!=0.0||y%1!=0.0))continue
   out.put(key+"H",x);out.put(key+"A",y)
  }; return out
 }
 override fun onDestroy(){reader.close(); super.onDestroy()}
}