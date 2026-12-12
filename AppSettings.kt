package com.perf.tuner

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.media.MediaPlayer
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** إعدادات التطبيق: كلها حالات حيّة، فتنعكس على الواجهة فور تغييرها */
object AppSettings {
    var rgbSpeed by mutableIntStateOf(2)          // 0 متوقف، 1 بطيء، 2 عادي، 3 سريع
    var blobs by mutableStateOf(true)             // الإضاءة الملونة خلف الزجاج
    var bgDim by mutableFloatStateOf(0.76f)       // تعتيم صورة الخلفية
    var haptics by mutableStateOf(true)           // اهتزاز خفيف عند الضغط
    var musicVolume by mutableFloatStateOf(0.6f)
    var autoplay by mutableStateOf(false)         // تشغيل الموسيقى عند فتح التطبيق
    private var sp: SharedPreferences? = null

    fun init(ctx: Context) {
        val p = ctx.getSharedPreferences("appsettings", 0)
        sp = p
        rgbSpeed = p.getInt("rgb", 2)
        blobs = p.getBoolean("blobs", true)
        bgDim = p.getFloat("dim", 0.76f)
        haptics = p.getBoolean("haptics", true)
        musicVolume = p.getFloat("vol", 0.6f)
        autoplay = p.getBoolean("auto", false)
    }

    fun save() {
        sp?.edit()?.putInt("rgb", rgbSpeed)?.putBoolean("blobs", blobs)?.putFloat("dim", bgDim)
            ?.putBoolean("haptics", haptics)?.putFloat("vol", musicVolume)?.putBoolean("auto", autoplay)?.apply()
    }

    val lite get() = rgbSpeed == 0 && !blobs && !haptics

    fun setLite(on: Boolean) {
        if (on) { rgbSpeed = 0; blobs = false; haptics = false } else { rgbSpeed = 2; blobs = true; haptics = true }
        save()
    }

    fun reset() {
        rgbSpeed = 2; blobs = true; bgDim = 0.76f; haptics = true; musicVolume = 0.6f; autoplay = false
        save()
    }
}

private fun shizukuState(): String = try {
    if (!rikka.shizuku.Shizuku.pingBinder()) "غير متصل — شغّل تطبيق Shizuku"
    else if (rikka.shizuku.Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED)
        "متصل ✔ (الإصدار " + rikka.shizuku.Shizuku.getVersion() + ")"
    else "متصل، لكن الصلاحية غير ممنوحة لهذا التطبيق"
} catch (e: Throwable) { "غير متاح" }

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().glass(18.dp, LocalHue.current).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.Black, fontSize = 15.sp)
        content()
    }
}

@Composable
private fun ToggleRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            if (desc.isNotEmpty()) Text(desc, color = Color(0xFF9E99C2), fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF7C4DFF)))
    }
}

@Composable
fun SettingsScreen(engine: Engine, player: MediaPlayer?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmReset by remember { mutableStateOf(false) }
    var shz by remember { mutableStateOf("…") }
    LaunchedEffect(Unit) { shz = withContext(Dispatchers.IO) { shizukuState() } }
    val version = remember {
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" } catch (e: Throwable) { "?" }
    }

    Box0(onClose) {
        Section("⚡ وضع الأداء الخفيف") {
            ToggleRow(
                "تخفيف التطبيق نفسه",
                "يوقف حركة RGB والإضاءة الملونة والاهتزاز، فيصير التطبيق أخف وأسلس على الهواتف الضعيفة.",
                AppSettings.lite
            ) { AppSettings.setLite(it) }
        }

        Section("🎨 المظهر") {
            Text("سرعة ألوان RGB", color = Color(0xFFB8B3D9), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("⏸ متوقف", "🐢 بطيء", "✨ عادي", "⚡ سريع").forEachIndexed { i, label ->
                    Chip(label, AppSettings.rgbSpeed == i, Color.White, Modifier.weight(1f)) { AppSettings.rgbSpeed = i; AppSettings.save() }
                }
            }
            ToggleRow("إضاءة ملوّنة خلف الزجاج", "الدوائر المضيئة المتحركة في الخلفية. إيقافها يوفر رسماً.", AppSettings.blobs) {
                AppSettings.blobs = it; AppSettings.save()
            }
            Text("تعتيم صورة الخلفية", color = Color(0xFFB8B3D9), fontSize = 12.sp)
            Slider(
                value = AppSettings.bgDim, onValueChange = { AppSettings.bgDim = it }, onValueChangeFinished = { AppSettings.save() },
                valueRange = 0.35f..0.95f,
                colors = SliderDefaults.colors(thumbColor = Color(0xFF7C4DFF), activeTrackColor = Color(0xFF7C4DFF))
            )
            GlassButton("🎨 تغيير لون التطبيق (ADB Lab ← Theme)", Modifier.fillMaxWidth()) { LabState.open = true }
        }

        Section("🎵 الصوت واللمس") {
            Text("مستوى الموسيقى: " + (AppSettings.musicVolume * 100).toInt() + "%", color = Color(0xFFB8B3D9), fontSize = 12.sp)
            Slider(
                value = AppSettings.musicVolume,
                onValueChange = { AppSettings.musicVolume = it; player?.setVolume(it, it) },
                onValueChangeFinished = { AppSettings.save() },
                colors = SliderDefaults.colors(thumbColor = Color(0xFF7C4DFF), activeTrackColor = Color(0xFF7C4DFF))
            )
            ToggleRow("تشغيل الموسيقى عند فتح التطبيق", "يعمل في المرة القادمة التي تفتح فيها التطبيق.", AppSettings.autoplay) {
                AppSettings.autoplay = it; AppSettings.save()
            }
            ToggleRow("اهتزاز خفيف عند الضغط", "على الأزرار الزجاجية.", AppSettings.haptics) { AppSettings.haptics = it; AppSettings.save() }
        }

        Section("🛡 Shizuku") {
            Text(shz, color = Color(0xFF7CFFB2), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassButton("🔑 طلب الصلاحية", Modifier.weight(1f)) {
                    try { rikka.shizuku.Shizuku.requestPermission(0) } catch (e: Throwable) {
                        Toast.makeText(ctx, "Shizuku غير متصل", Toast.LENGTH_SHORT).show()
                    }
                }
                GlassButton("↻ تحديث", Modifier.weight(1f)) { scope.launch { shz = withContext(Dispatchers.IO) { shizukuState() } } }
            }
            GlassButton("📲 فتح تطبيق Shizuku", Modifier.fillMaxWidth()) {
                val i = ctx.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (i != null) ctx.startActivity(i) else Toast.makeText(ctx, "تطبيق Shizuku غير مثبّت", Toast.LENGTH_SHORT).show()
            }
        }

        Section("💾 البيانات") {
            GlassButton("♻ استعادة كل تعديلات الأداء", Modifier.fillMaxWidth()) {
                scope.launch {
                    val n = withContext(Dispatchers.IO) { restoreEverything(engine) }
                    Toast.makeText(ctx, "♻ استُعيد $n", Toast.LENGTH_LONG).show()
                }
            }
            GlassButton("🧹 مسح سجل أوامر الطرفية", Modifier.fillMaxWidth()) {
                ctx.getSharedPreferences("adblab", 0).edit().remove("hist").apply()
                Toast.makeText(ctx, "🧹 مُسح السجل", Toast.LENGTH_SHORT).show()
            }
            GlassButton("↺ إعادة ضبط إعدادات التطبيق", Modifier.fillMaxWidth()) { confirmReset = true }
        }

        Section("ℹ حول") {
            val info = "Perf Tuner $version\n" + Build.MANUFACTURER + " " + Build.MODEL + "\nAndroid " + Build.VERSION.RELEASE +
                " (API " + Build.VERSION.SDK_INT + ")\nShizuku: " + shz
            Text(info, color = Color(0xFFB8B3D9), fontSize = 12.sp)
            GlassButton("📋 نسخ معلومات التشخيص", Modifier.fillMaxWidth()) {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("perftuner", info))
                Toast.makeText(ctx, "📋 نُسخ", Toast.LENGTH_SHORT).show()
            }
            Text("Made by Omar Dhaifawi", color = Color(0xFF8E89B0), fontSize = 11.sp)
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmReset) {
        GlassAlert(
            onDismissRequest = { confirmReset = false },
            confirmButton = { Button(onClick = { confirmReset = false; AppSettings.reset(); player?.setVolume(0.6f, 0.6f) }) { Text("إعادة ضبط") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("إلغاء") } },
            title = { Text("↺ إعادة ضبط الإعدادات", fontSize = 15.sp) },
            text = { Text("ترجع سرعة RGB والتعتيم والصوت والاهتزاز لقيمها الأصلية. لا يمسّ تعديلات الأداء ولا حسابك.") }
        )
    }
}

/** إطار الشاشة: عنوان + زر إغلاق + محتوى قابل للتمرير */
@Composable
private fun Box0(onClose: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xF00B0B18), Color(0xF016122E))))
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("⚙ الإعدادات", Modifier.weight(1f), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black)
                TextButton(onClick = onClose) { Text("✕", fontSize = 20.sp, color = Color.White) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content()
            }
        }
    }
}
