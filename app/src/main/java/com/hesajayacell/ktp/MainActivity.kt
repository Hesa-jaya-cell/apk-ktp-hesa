package com.hesajayacell.ktp

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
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
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.BufferedReader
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
            val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                result.data?.extras?.getParcelable("data", Bitmap::class.java)
            } else {
                @Suppress("DEPRECATION")
                result.data?.extras?.get("data") as? Bitmap
            }
            bitmap?.let { prosesOcr(it) }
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
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            ambilFotoLauncher.launch(intent)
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
                val angkaBersih = teks.replace(Regex("(?<=\\d)\\s+(?=\\d)"), "")
                val matchNik = Regex("""\b\d{16}\b""").find(angkaBersih)
                if (matchNik != null) {
                    etNik.setText(matchNik.value)
                }

                val barisList = teks.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val idxNama = barisList.indexOfFirst {
                    it.startsWith("Nama", ignoreCase = true) || it.equals("Nama", ignoreCase = true)
                }
                if (idxNama != -1) {
                    val barisSama = barisList[idxNama]
                    val setelahTitikDua = barisSama.substringAfter(":", "").trim()
                    if (setelahTitikDua.length >= 2) {
                        etNama.setText(setelahTitikDua)
                    } else if (idxNama + 1 < barisList.size) {
                        etNama.setText(barisList[idxNama + 1])
                    }
                }

                Toast.makeText(this, "OCR selesai, periksa NIK & Nama", Toast.LENGTH_SHORT).show()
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
