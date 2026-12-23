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
    fun result(text:String?) {
        if(text==null) return
        runCatching { link.useLocal(true,text) }.onFailure {
            Toast.makeText(context,"请使用电脑「手写」侧栏中最新的配对码",Toast.LENGTH_LONG).show()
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
    Text(if(link.local) "局域网 · "+link.status else "同一 Wi-Fi 或热点，无需互联网")
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Button(onClick={
            camera.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setOrientationLocked(false).setBeepEnabled(false).setPrompt("扫描电脑「手写」侧栏的配对码"))
        }) { Text("扫码配对") }
        TextButton(onClick={ image.launch("image/*") }) { Text("从图片识别") }
    }
    if(link.local && link.wide) TextButton(onClick={link.useLocal(false)}) { Text("切换到跨网直连") }
    if(!link.local && link.lan.paired) TextButton(onClick={link.useLocal(true)}) { Text("切换到局域网直连") }
}
