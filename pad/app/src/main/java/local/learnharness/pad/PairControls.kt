package local.learnharness.pad

import android.graphics.ImageDecoder
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PairControls(link:WirelessLink) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var scanned by remember { mutableStateOf<String?>(null) }
    fun result(text:String?) { if(text!=null) scanned=text }
    scanned?.let { code ->
        AccessDialog("连接这台电脑",false,{scanned=null}) { share ->
            scanned=null
            runCatching { link.useLocal(true,code,share) }.onFailure {
                Toast.makeText(context,"请使用电脑「手写」侧栏中最新的配对码",Toast.LENGTH_LONG).show()
            }
        }
    }
    val camera=rememberLauncherForActivityResult(ScanContract()) { result(it.contents) }
    val image=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri->
        if(uri!=null) scope.launch {
            val text=withContext(Dispatchers.IO) {
                runCatching {
                    val source=ImageDecoder.createSource(context.contentResolver,uri)
                    val bitmap=ImageDecoder.decodeBitmap(source) { decoder,info,_ ->
                        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetSampleSize((maxOf(info.size.width,info.size.height)/1400).coerceAtLeast(1))
                    }
                    val w=bitmap.width
                    val h=bitmap.height
                    val pixels=IntArray(w*h)
                    bitmap.getPixels(pixels,0,w,0,0,w,h)
                    bitmap.recycle()
                    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w,h,pixels)))).text
                }.getOrDefault("")
            }
            result(text)
        }
    }
    Text(if(link.experimental) link.status else if(link.roaming) "自动直连 · "+link.status else if(link.local) "局域网 · "+link.status else "无线连接 · 扫描电脑「手写」里的配对码")
    StudyAccessRow(link.access)
    if(link.enrollment.isNotEmpty()) Text(link.enrollment,color=MaterialTheme.colorScheme.primary)
    Text("iroh 实验版会使用公共加密中继，直连可用时自动切换。",style=MaterialTheme.typography.bodySmall)
    if(!link.experimental && link.iroh.paired) TextButton(onClick={link.useIroh()}) { Text("切换到 iroh") }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Button(onClick={
            camera.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setOrientationLocked(false).setBeepEnabled(false).setPrompt("扫描电脑「手写」侧栏的配对码"))
        }) { Text("扫码配对") }
        TextButton(onClick={ image.launch("image/*") }) { Text("从图片识别") }
    }
    if(!link.roaming && link.hasProfile) TextButton(onClick={link.useRoaming()}) { Text("切换到自动直连") }
    if((link.local || link.roaming) && link.wide) TextButton(onClick={link.useLocal(false)}) { Text("切换到跨网直连") }
    if(!link.local && link.lan.paired) TextButton(onClick={link.useLocal(true)}) { Text("切换到局域网直连") }
}
