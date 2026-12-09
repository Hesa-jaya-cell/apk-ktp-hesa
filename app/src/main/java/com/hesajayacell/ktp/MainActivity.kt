private fun bacaBitmapDenganRotasi(file: File): Bitmap? {
        val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        return try {
            val exif = androidx.exifinterface.media.ExifInterface(file.absolutePath)
            val orientation = exif.getAttributeInt(
                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
            )
            val matrix = android.graphics.Matrix()
            when (orientation) {
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                else -> return bitmap
            }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (_: Exception) {
            bitmap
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

                // Normalisasi karakter mirip angka khusus untuk mencari NIK 16 digit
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
                    val setelahTitikDua = barisList[idxNamaLabel].substringAfter(":", "").trim()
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
