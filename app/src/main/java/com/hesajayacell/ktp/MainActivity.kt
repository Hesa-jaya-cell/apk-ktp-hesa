package com.hesajayacell.ktp

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TransaksiKtp(
    val waktu: String,
    val uidNfc: String,
    val nik: String,
    val nama: String,
    val noHp: String,
    val nominal: Long
)

class MainActivity : AppCompatActivity() {

    private var nfcAdapter: NfcAdapter? = null
    private val gson = Gson()
    private val prefsName = "hesa_jaya_ktp_prefs"
    private val keyData = "list_transaksi"
    private val daftar = mutableListOf<TransaksiKtp>()
    private var photoUri: Uri? = null
    private var currentPhotoFile: File? = null

    private lateinit var tvNfcStatus: TextView
    private lateinit var etUidNfc: EditText
    private lateinit var etNik: EditText
    private lateinit var etNama: EditText
    private lateinit var etNoHp: EditText
    private lateinit var etNominal: EditText
    private lateinit var tvRiwayat: TextView

    private val ambilFotoLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val file = currentPhotoFile
            if (file != null && file.exists()) {
                val bitmap = bacaBitmapDenganRotasi(file)
                if (bitmap != null) {
                    prosesOcr(bitmap)
                    return@registerForActivityResult
                }
            }
            val fallbackBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                result.data?.extras?.getParcelable("data", Bitmap::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.data?.extras?.get("data") as? Bitmap
            }
            fallbackBitmap?.let { prosesOcr(it) }
        }
    }

    private val buatBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        uri?.let {
            try {
                contentResolver.openOutputStream(it)?.use { out ->
                    out.write(gson.toJson(daftar).toByteArray())
                }
                Toast.makeText(this, "Backup berhasil disimpan!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Gagal backup: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val pilihRestoreLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            try {
                val isi = contentResolver.openInputStream(it)?.use { input ->
                    BufferedReader(InputStreamReader(input)).readText()
                } ?: return@let
                val type = object : TypeToken<List<TransaksiKtp>>() {}.type
                val hasil: List<TransaksiKtp> = gson.fromJson(isi, type)
                daftar.clear()
                daftar.addAll(hasil)
                simpanLokal()
                renderRiwayat()
                Toast.makeText(this, "Restore berhasil (${daftar.size} data)", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "File backup tidak sesuai", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvNfcStatus = findViewById(R.id.tvNfcStatus)
        etUidNfc = findViewById(R.id.etUidNfc)
        etNik = findViewById(R.id.etNik)
        etNama = findViewById(R.id.etNama)
        etNoHp = findViewById(R.id.etNoHp)
        etNominal = findViewById(R.id.etNominal)
        tvRiwayat = findViewById(R.id.tvRiwayat)

        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        if (nfcAdapter == null) {
            tvNfcStatus.text = "NFC: Perangkat ini tidak memiliki sensor NFC (bisa pakai OCR/input)."
        } else if (nfcAdapter?.isEnabled == false) {
            tvNfcStatus.text = "NFC: Mati. Aktifkan NFC di pengaturan HP untuk membaca tap kartu."
        }

        muatLokal()
        renderRiwayat()

        findViewById<Button>(R.id.btnScanFoto).setOnClickListener {
            bukaKameraPenuh()
        }

        findViewById<Button>(R.id.btnSimpan).setOnClickListener {
            simpanTransaksi()
        }

        findViewById<Button>(R.id.btnBackup).setOnClickListener {
            val tgl = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
            buatBackupLauncher.launch("backup-hesa-jaya-ktp-$tgl.json")
        }

        findViewById<Button>(R.id.btnRestore).setOnClickListener {
            pilihRestoreLauncher.launch(arrayOf("application/json", "*/*"))
        }
    }

    private fun bukaKameraPenuh() {
        try {
            val dir = File(cacheDir, "ktp_ocr").apply { mkdirs() }
            val photoFile = File(dir, "ktp_${System.currentTimeMillis()}.jpg")
            currentPhotoFile = photoFile
            val uri = FileProvider.getUriForFile(this, "${applicationContext.packageName}.fileprovider", photoFile)
            photoUri = uri

            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ambilFotoLauncher.launch(intent)
        } catch (_: Exception) {
            ambilFotoLauncher.launch(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
        }
    }

    private fun bacaBitmapDenganRotasi(file: File): Bitmap? {
        val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        return try {
            val exif = ExifInterface(file.absolutePath)
            val orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                else -> return bitmap
            }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (_: Exception) {
            bitmap
        }
    }

    override fun onResume() {
        super.onResume()
        nfcAdapter?.let { adapter ->
            if (adapter.isEnabled) {
                val intent = Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_MUTABLE
                } else {
                    0
                }
                val pendingIntent = PendingIntent.getActivity(this, 0, intent, flags)
                adapter.enableForegroundDispatch(this, pendingIntent, null, null)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        nfcAdapter?.disableForegroundDispatch(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val tag: Tag? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        }
        tag?.let {
            val uid = it.id.joinToString("") { b -> "%02X".format(b) }
            etUidNfc.setText(uid)
            tvNfcStatus.text = "NFC Terdeteksi! UID: $uid"
            Toast.makeText(this, "Kartu terbaca: $uid", Toast.LENGTH_SHORT).show()
        }
    }

    private fun prosesOcr(bitmap: Bitmap) {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                val teks = visionText.text
                var dapatNik = false
                var dapatNama = false

                val kandidatAngka = teks
                    .replace(Regex("(?<=\\d|[OoIl])\\s+(?=\\d|[OoIl])"), "")
                    .replace('O', '0')
                    .replace('o', '0')
                    .replace('I', '1')
                    .replace('l', '1')

                val matchNik = Regex("""(?<!\d)\d{16}(?!\d)""").find(kandidatAngka)
                if (matchNik != null) {
                    etNik.setText(matchNik.value)
                    dapatNik = true
                }

                val labelAbaikan = setOf(
                    "PROVINSI", "KABUPATEN", "KOTA", "NIK", "NAMA",
                    "TEMPAT/TGL LAHIR", "TEMPAT", "TGL LAHIR", "JENIS KELAMIN",
                    "GOL. DARAH", "GOL DARAH", "ALAMAT", "RT/RW", "KEL/DESA",
                    "KECAMATAN", "AGAMA", "STATUS PERKAWINAN", "PEKERJAAN",
                    "KEWARGANEGARAAN", "BERLAKU HINGGA", "INDONESIA"
                )

                val barisList = teks.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val idxNamaLabel = barisList.indexOfFirst {
                    it.equals("Nama", ignoreCase = true) || it.startsWith("Nama", ignoreCase = true)
                }

                if (idxNamaLabel != -1) {
                    val barisSama = barisList[idxNamaLabel]
                    val setelahTitikDua = barisSama.substringAfter(":", "").trim()
                    if (setelahTitikDua.length >= 2) {
                        etNama.setText(setelahTitikDua)
                        dapatNama = true
                    } else if (idxNamaLabel + 1 < barisList.size) {
                        val kandidat = barisList[idxNamaLabel + 1]
                        if (kandidat.none { it.isDigit() } && kandidat.uppercase(Locale.getDefault()) !in labelAbaikan) {
                            etNama.setText(kandidat)
                            dapatNama = true
                        }
                    }
                }

                if (!dapatNama) {
                    val kandidatNama = barisList.firstOrNull { line ->
                        val upper = line.uppercase(Locale.getDefault())
                        line.length >= 3 &&
                            line.none { it.isDigit() } &&
                            !upper.contains("PROVINSI") &&
                            !upper.contains("KABUPATEN") &&
                            !upper.contains("KECAMATAN") &&
                            !upper.contains("KELURAHAN") &&
                            !upper.contains("ALAMAT") &&
                            !upper.contains("BERLAKU") &&
                            !upper.contains("AGAMA") &&
                            !upper.contains("PEKERJAAN") &&
                            !upper.contains("KAWIN") &&
                            upper !in labelAbaikan
                    }
                    if (kandidatNama != null) {
                        etNama.setText(kandidatNama)
                        dapatNama = true
                    }
                }

                val pesan = when {
                    dapatNik && dapatNama -> "NIK & Nama terdeteksi otomatis, silakan cek ulang"
                    dapatNik -> "NIK terdeteksi, lengkapi Nama secara manual"
                    dapatNama -> "Nama terdeteksi, lengkapi NIK secara manual"
                    else -> "Teks belum terbaca jelas, silakan isi NIK & Nama manual"
                }
                Toast.makeText(this, pesan, Toast.LENGTH_LONG).show()
            }
            .addOnFailureListener {
                Toast.makeText(this, "OCR gagal, silakan ketik manual", Toast.LENGTH_SHORT).show()
            }
    }

    private fun simpanTransaksi() {
        val nik = etNik.text.toString().trim()
        val nama = etNama.text.toString().trim()
        val noHp = etNoHp.text.toString().trim()
        val nominal = etNominal.text.toString().trim().toLongOrNull() ?: 0L
        val uid = etUidNfc.text.toString().trim().ifEmpty { "-" }

        if (nik.length != 16 || nama.isEmpty() || noHp.isEmpty()) {
            Toast.makeText(this, "Lengkapi NIK (16 digit), Nama, dan No. HP", Toast.LENGTH_SHORT).show()
            return
        }
        if (nominal <= 10_000_000L) {
            Toast.makeText(this, "Nominal harus di atas Rp10.000.000", Toast.LENGTH_SHORT).show()
            return
        }

        val waktu = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        daftar.add(0, TransaksiKtp(waktu, uid, nik, nama, noHp, nominal))
        simpanLokal()
        renderRiwayat()

        etUidNfc.text.clear()
        etNik.text.clear()
        etNama.text.clear()
        etNoHp.text.clear()
        etNominal.text.clear()
        Toast.makeText(this, "Data tersimpan di HP", Toast.LENGTH_SHORT).show()
    }

    private fun simpanLokal() {
        getSharedPreferences(prefsName, MODE_PRIVATE)
            .edit()
            .putString(keyData, gson.toJson(daftar))
            .apply()
    }

    private fun muatLokal() {
        val raw = getSharedPreferences(prefsName, MODE_PRIVATE).getString(keyData, null) ?: return
        try {
            val type = object : TypeToken<List<TransaksiKtp>>() {}.type
            val list: List<TransaksiKtp> = gson.fromJson(raw, type)
            daftar.clear()
            daftar.addAll(list)
        } catch (_: Exception) {
        }
    }

    private fun renderRiwayat() {
        if (daftar.isEmpty()) {
            tvRiwayat.text = "Belum ada data tersimpan."
            return
        }
        tvRiwayat.text = daftar.joinToString("\n\n") {
            "[${it.waktu}] Rp ${"%,d".format(it.nominal)}\n${it.nama} | NIK: ${it.nik} | HP: ${it.noHp} | NFC: ${it.uidNfc}"
        }
    }
}
