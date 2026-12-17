# Analisis Desain: Deteksi Host report Berbasis Konten, Keputusan User, dan Verifikasi Server

Status: **desain/analisis saja — belum diimplementasikan**

Dokumen ini merangkum rancangan fitur deteksi judi online (host report) yang menjangkau
halaman yang nama domain/URL-nya tidak menunjukkan ciri host report, tanpa memblokir
situs berita atau konten editorial yang *membahas* host report. Desain melibatkan dua
repo:

- **Atomic** — aplikasi browser Android (client).
- **Yue-AdBlock** — server remote policy/filter di `https://yue.v-va.cc`.

---

## 1. Ringkasan alur yang diusulkan

```
Domain/URL dikenal host report (blocklist/keyword host)?
  └─ Ya → blokir sebelum halaman dimuat (perilaku existing)

Domain tidak dikenal → halaman dimuat → scan konten
  └─ Skor host report tinggi + bukan editorial → prompt ke user
        ├─ "Blokir domain"  → blokir lokal + masuk antrian laporan
        └─ "Biarkan"        → keputusan disimpan lokal, tidak dilaporkan

Antrian laporan → terkirim terjadwal ke yue.v-va.cc (ikut siklus sync client)
  → disimpan di MongoDB server → verifikasi terjadwal di jaringan privat
    (GitHub Actions hanya sebagai pemicu terproteksi)
  → terkonfirmasi host report → masuk curated list → host_domains.txt
  → tersync ke semua client → terblokir pre-load di masa depan
```

Prinsip utamanya: **deteksi otomatis hanya menghasilkan pertanyaan ke user.**
Keputusan blokir bersifat lokal milik user; list global hanya bertambah setelah
verifikasi server.

---

## 2. Kondisi saat ini (hasil audit kode)

### 2.1 Atomic (client)

| Komponen | Kondisi |
|---|---|
| `BlockingService.isJudolHost()` | Deteksi dari **hostname saja**: blocklist host + brand keyword hardcoded + `gambling_strict.txt` (1 keyword cocok) + `gambling_moderate.txt` (≥2 keyword). Hasil di-cache per host. |
| `SystemWebViewClient.shouldInterceptRequest` | Blokir request ke host host report (`isJudolHost`) dan host terblokir (`isHostBlocked`). Hanya aktif bila adblock aktif; whitelist user/host dilewati; static asset & stylesheet dikecualikan dari blokir level-host. |
| `SystemWebViewSession.shouldSkipOnBack()` | Heuristic terpisah khusus tombol Back: keyword + TLD mencurigakan + exact domain list, dengan `safeHostPrefixes` (google, youtube, detik, kompas, tempo, dll). Tidak memblokir navigasi utama. |
| `KeywordDetector` | Menghitung sinyal host report dari host **dan** URL, tapi jalur `StrategyPipeline.shouldBlock(...)` tidak ditemukan pemanggilnya di request path aktif. |
| `AdRemovalScripts` (JS) | Memindai teks elemen untuk iklan dan consent popup. Pola `casino`/`gambling`/`betting` hanya dicek pada atribut URL elemen (src/href/action), bukan klasifikasi isi halaman. |
| Blokir manual user | Sudah ada mekanisme `customAdBlockFilters` (`SettingsRepositoryImpl.addCustomAdBlockFilter`) dan `adblockWhitelistedDomains`. |
| Remote sync | `StrategyApi` hanya GET (`/adblock/metadata`, `/adblock/policy`, `/adblock/rules/{name}`). Base URL sudah `https://yue.v-va.cc` (`BuildConfig.ADBLOCK_BASE_URL`). Sync hanya saat app dibuka dengan cooldown 6 jam (`AdBlockEngine:147-162`); tidak ada WorkManager. `FilterSyncEngine` mengunduh rule berdasarkan hash di metadata. |
| Server fetch | Tidak ada fetcher halaman dari client; semua deteksi lokal. |

**Belum ada:** scan isi halaman untuk memutuskan "halaman ini host report", pengecualian
berita/editorial berbasis konten, prompt keputusan user, dan pengiriman laporan
ke server.

### 2.2 Yue-AdBlock (server)

| Komponen | Kondisi |
|---|---|
| Endpoint | Semuanya GET: `/adblock/metadata`, `/adblock/policy`, `/adblock/profiles`, `/adblock/rules/:ruleName`, `/adblock/sync` (`src/endpoints/adblock/adblock.endpoint.ts`). |
| Framework | Elysia + `mountRoutes` sudah mendukung method POST dan validasi body Zod per-route (`src/lib/endpoint/index.ts:56-88`); CORS sudah mengizinkan POST. |
| Penyimpanan | **Tidak ada database.** Dependensi hanya `elysia` dan `zod`. Filesystem Vercel read-only di runtime; `RuleStore` hanya cache in-memory yang hilang saat cold start (`src/modules/adblock/rule-store.ts:3-10`). |
| Config | Env saat ini: `APP_NAME`, `PORT`, `NODE_ENV`, `CORS_ORIGINS`, `SYNC_SECRET` (`src/infrastructure/config/index.ts:15-21`). |
| Pipeline list | File curated di `lists/*.json` → output dideklarasikan di `scripts/sources.json` (kind: `abp-hosts`/`plain-domains`/`lines`, `metadataKey`, `customList`) → `scripts/sync-rules.ts` compile, dedupe, sort, hash → `public/adblock/rules/*.txt` + `metadata.json`. File di `public/` adalah hasil generate, tidak boleh diedit manual. |
| Penjadwalan | GitHub Actions cron harian 03:17 UTC (`.github/workflows/sync-rules.yml`) menjalankan sync, auto-commit rules/metadata, lalu Vercel redeploy. Runtime juga bisa refresh in-memory lewat `GET /adblock/sync` (dilindungi `x-sync-key`/`SYNC_SECRET`) atau lazy sync saat read pertama. |

**Belum ada:** endpoint penerimaan laporan, persistent store untuk antrean
laporan, verifier terjadwal, dan rule file khusus domain host report terverifikasi.

---

## 3. Tujuan dan bukan tujuan

Tujuan:

1. Menangkap halaman host report di domain yang terlihat acak — hostname tidak mengandung
   keyword, belum ada di blocklist, mirror baru.
2. Tidak memblokir berita/konten editorial yang membahas host report.
3. User yang memutuskan; blokir lokal berlaku seketika tanpa menunggu server.
4. Hanya domain yang **user pilih blokir** yang dikirim ke server untuk diverifikasi.
5. Domain yang terkonfirmasi host report memperkaya list bersama dan tersync ke semua
   client melalui pipeline existing.
6. Privasi: tidak ada isi halaman, cookie, atau URL lengkap yang dikirim.

Bukan tujuan (di luar cakupan desain ini):

- Membuka konten di balik login/paywall/captcha, atau konten DRM/video.
- OCR untuk teks di gambar/canvas, atau membaca isi iframe lintas-origin.
- Auto-blokir global hanya dari satu laporan client.
- Sistem akun pengguna.

---

## 4. Model deteksi konten

Scan berjalan **setelah halaman selesai dirender** (`onPageFinished`), karena
yang dinilai adalah konten yang benar-benar dilihat user — bukan crawler. Ini
berarti halaman yang tidak terindeks search engine tetap bisa dinilai, selama
teksnya terekspos sebagai DOM text.

### 4.1 Kapan halaman menjadi kandidat scan

- Main frame HTTP(S) dengan adblock aktif.
- Bukan whitelist user/host dan bukan domain keputusan "biarkan" yang masih berlaku.
- Belum terblokir oleh deteksi hostname pada lapisan pertama.
- Bukan domain editorial tepercaya (allowlist, lihat §4.3).
- Satu kali per navigasi; URL SPA yang berubah dapat memicu rescan terbatas.

### 4.2 Ekstraksi fitur (di JS, hasil agregat yang kembali ke Kotlin)

Dibatasi panjang dan jumlah node, meniru pola pembatasan di `AdRemovalScripts`
(hindari kuadratik dan main-thread freeze). Diambil: judul, heading, teks
terlihat utama, teks+href tombol/link, form, meta description, dan sinyal
JSON-LD/`og:type`. Dibuang: `<script>`, `<style>`, `<noscript>`, elemen
tersembunyi, serta konten iframe/container iklan pihak ketiga (itu wilayah
cosmetic filter, bukan penilaian atas halaman itu sendiri).

Yang dikembalikan ke Kotlin adalah **fitur teragregasi** (hitung sinyal, rasio
teks, ada/tidaknya schema, dsb.), bukan seluruh teks halaman.

### 4.3 Dua skor: host report vs editorial

Keputusan tidak diambil dari jumlah kata "judi" semata, melainkan niat komersial
dibandingkan niat editorial.

Sinyal host report (menaikkan skor host report):

- CTA khas: DAFTAR, LOGIN, DEPOSIT, WITHDRAW, RTP LIVE, LINK ALTERNATIF,
  BONUS NEW MEMBER, dan sejenisnya pada tombol/link.
- Frasa transaksional: deposit pulsa/QRIS/e-wallet, min depo, wd cair,
  garansi kekalahan, pola gacor/scatter/maxwin dalam konteks promosi,
  bonus new member, dan nama provider permainan (mis. PG Soft, Pragmatic Play)
  dalam konteks promosi yang sama.
- Banyak outbound link ke host yang sudah terkonfirmasi host report/blocklist,
  atau daftar mirror/link alternatif.
- Keyword stuffing pada judul/heading; tombol CS Telegram/WhatsApp melayang;
  form deposit/registrasi member judi.

Sinyal editorial (menaikkan skor editorial):

- JSON-LD `NewsArticle`/`Article` atau `og:type=article`.
- `<article>`/`<main>` berisi paragraf panjang, byline penulis, tanggal
  publikasi/perubahan.
- Domain masuk allowlist rumah media (remote, dapat diperbarui).
- Rasio teks : link tinggi; tidak ada form deposit atau CTA judi milik sendiri.

Aturan keputusan awal (threshold perlu dikalibrasi saat shadow mode):

- Skor editorial kuat **dan** tanpa sinyal transaksional milik sendiri → lolos,
  walaupun kata host report sering muncul (artikel berita tentang pemberantasan host report).
- Skor host report tinggi **dan** ada sinyal CTA/transaksional/link host report milik sendiri
  **dan** skor editorial rendah → prompt ke user.
- Zona ambigu → tidak di-prompt; dicatat untuk kalibrasi.

Kata kunci yang dipakai adalah daftar existing (`gambling_strict.txt`,
`gambling_moderate.txt` dari asset/sync) ditambah daftar frasa konten baru yang
juga disync dari server. Hasil keputusan per-URL di-cache dengan versi/hash rule.

### 4.4 Batasan yang disadari

- Teks di gambar/banner, `<canvas>`, video/DRM, dan iframe lintas-origin tidak
  terbaca oleh scan teks DOM (perlu OCR/akses terpisah — di luar fase awal).
- Konten di balik login wall/paywall/`captcha` hanya terbaca sebatas yang sudah
  dirender untuk user; rescan setelah navigasi berikutnya dapat membantu.
- Konten lazy-load yang baru muncul setelah scroll/click dapat luput dari satu
  kali scan — mitigasinya rescan terbatas pada perubahan URL dan idle, bukan
  pengamatan DOM tanpa batas.

---

## 5. Prompt dan keputusan user

Prompt adalah dialog native browser (bukan konten web), muncul setelah scan.
Halaman di belakangnya dapat dibuat blur melalui injeksi JS agar user tidak
langsung terpapar isinya sebelum memutuskan.

Isi prompt (ringkas, menyebut sinyal yang ditemukan, bukan vonis):

```
Halaman ini mencurigakan sebagai situs judi online.
Ditemukan: tombol deposit, RTP live, link ke situs terblokir.

[Blokir domain ini] [Biarkan]
```

- **Blokir domain** → host yang sedang dibuka (www/m dibersihkan) langsung
  diblokir lokal, navigasi diarahkan ke halaman blokir, dan laporan valid
  dimasukkan ke antrian pengiriman (§6).
- **Biarkan** → tidak ada laporan. Keputusan disimpan lokal per-host dengan
  masa berlaku (usulan: 30 hari) agar prompt tidak berulang. Ini bukan
  whitelist iklan; aturan adblock lain tetap berlaku.
- Jika prompt ditutup tanpa pilihan, tidak ada keputusan yang disimpan selain
  tidak mem-prompt ulang pada navigasi yang sama.

Blokir lokal dapat dicabut kapan pun dari layar Adblock Filters. Jika blokir
dicabut sebelum laporan terkirim, entri antrian untuk host itu dibatalkan.

Di tab private/incognito (usulan): jangan simpan keputusan permanen dan jangan
masukkan laporan ke antrian — blokir sesi saja bila user memilihnya.

---

## 6. Antrian laporan lokal dan penjadwalan client

### 6.1 Payload minimal

Hanya domain yang user blokir yang dikirim. Query string, fragment, dan
userinfo dibuang dari URL (sering berisi token referral/akun); path dipotong
secukupnya untuk dedupe server.

```json
{
  "reportId": "uuid",
  "host": "mirror88.xyz",
  "path": "/home",
  "source": "CONTENT_SCAN",
  "signals": ["CTA_DEPOSIT", "RTP_LIVE", "OUTBOUND_HOST_REPORT_LINKS"],
  "judolScore": 82,
  "editorialScore": 8,
  "detectedAt": "2026-12-12T00:00:00Z",
  "appVersion": "x.y.z",
  "ruleHash": "abc123..."
}
```

Tidak ada teks halaman, cookie, device ID, atau URL penuh.

### 6.2 Penyimpanan dan pengiriman

- Antrian persisten di device (file JSON di `filesDir/adblock/`), terdedupe
  per host, dengan batas jumlah agar tidak menumpuk tanpa batas.
- Pengiriman menumpang siklus sync existing: pada awal `FilterSyncEngine.sync()`
  (app dibuka, cooldown 6 jam), antrian di-flush sebagai batch (usulan maks.
  20 laporan per request) ke endpoint baru (§7). Entri hanya dihapus setelah
  server membalas sukses untuk ID tersebut (termasuk balasan duplikat).
- Kegagalan jaringan tidak menghapus antrian; dicoba lagi pada siklus berikutnya.
- Fase awal tidak menambah WorkManager; penjadwalan background reguler
  adalah pekerjaan lanjutan opsional.

---

## 7. Server Yue-AdBlock: penerimaan dan verifikasi

### 7.1 Ingress laporan

Endpoint baru mengikuti pola module existing (route config + controller +
validasi Zod di `src/lib/endpoint/index.ts`):

```
POST /adblock/host-reports
→ 202 { accepted: [reportId...], duplicates: [reportId...] }
```

Karena tidak ada akun pengguna, endpoint ini publik dan tidak tepercaya:

- Skema Zod ketat: hostname valid (validator mirip `isValidHostname` di
  `src/lib/rulesync/engine.ts:48-62`), tidak ada IP privat/lokalhost,
  panjang host/path dibatasi, `signals` berupa enum.
- Rate-limit **di server Yue-AdBlock** (bukan hanya andalan platform):
  per IP ada batas request dan jumlah laporan per jendela waktu (fixed window,
  nilai awal usulan: maks. 20 laporan per batch, ±60 request/jam/IP dan
  ±500 laporan/hari/IP — angka final dikonfigurasi lewat env dan disesuaikan
  dengan perilaku NAT bersama). Counter disimpan di MongoDB collection
  `rate_limits` dengan satu operasi atomik per batch (`findOneAndUpdate`
  upsert + `$inc`), key berupa hash HMAC dari IP (IP mentah tidak disimpan di
  collection laporan), dan index TTL untuk membersihkan window lama.
  Saat limit terlampaui server membalas `429` (format `ODataError` existing)
  disertai header `Retry-After`. Ukuran body juga dibatasi di layer server.
- Server tidak pernah memakai `judolScore` dari client sebagai bukti tunggal.

### 7.2 Penyimpanan persisten: MongoDB (keputusan terkunci)

Runtime Vercel tidak dapat menyimpan antrean secara andal, jadi wajib ada
store eksternal. **Keputusannya: MongoDB**, karena Yue-AdBlock adalah proyek
open source — operator lain yang self-host server cukup menjalankan MongoDB
sendiri (lokal/VM/Docker), tanpa bergantung ke layanan hosted tertentu.
Koneksi diatur lewat env `MONGODB_URI` (default dev:
`mongodb://localhost:27017/yue-adblock`; production boleh Atlas atau instance
sendiri) memakai driver resmi `mongodb` untuk Node/Bun.

Dua collection:

- `judol_reports` — satu dokumen per laporan: `_id` = reportId client,
  `host` (kanonik lowercase), `path`, `signals`, `source`, `appVersion`,
  `ruleHash`, skor dari client (bukti pendukung, tidak tepercaya), `receivedAt`.
  Index unik pada `_id` membuat ingestion idempoten (pengiriman ulang aman).
- `judol_candidates` — satu dokumen per host (`_id` = host): `reportCount`,
  gabungan `signals`, `firstReportedAt`, `lastReportedAt`, `status`
  (`PENDING`, `VERIFIED_JUDOL`, `REJECTED`, `INCONCLUSIVE`, `EXPORTED`),
  ringkasan bukti verifikasi, `exportedAt`.
  Index pada `{status, lastReportedAt}` untuk antrean verifier.
- `rate_limits` — satu dokumen per (hash IP, jendela waktu) untuk rate-limit
  §7.1: `count`, `reportCount`, `expiresAt` dengan TTL index. Sengaja
  terpisah dari `judol_reports` agar IP mentah/history request tidak menempel
  pada data laporan.

Alur tulisnya tanpa transaksi multi-collection (agar tetap jalan di MongoDB
standalone untuk self-host): insert report dulu (unik) → upsert candidate
dengan `$inc`/`$addToSet`/`$min`/`$max`. Jika langkah kedua gagal, job
verifikasi dapat membangun ulang agregat dari `judol_reports`. Index dibuat
idempoten saat startup/first-use script, tanpa framework migrasi.

Penanganan koneksi: client di-cache di module level (pola yang aman untuk
serverless function) dengan pool kecil, dan hanya dipakai proses aplikasi/
verifier yang berada di jaringan privat yang sama dengan MongoDB.

**MongoDB tidak boleh dapat diakses dari publik.** Syaratnya:

- MongoDB hanya di jaringan privat bersama aplikasi — misalnya satu
  `docker-compose` dengan service Mongo **tanpa `ports:`** yang dipublikasikan
  (hanya `expose`/jaringan internal compose), atau `bindIp` ke localhost/private
  network di satu host. Firewall/security group default-deny untuk port Mongo
  (27017) dari internet.
- Kalau memakai Atlas, network access list tidak boleh `0.0.0.0/0`; hanya
  egress aplikasi/private connectivity yang diizinkan. Konsekuensinya,
  deployment production yang memenuhi syarat ini harus menempatkan aplikasi
  dan MongoDB dalam jaringan privat yang sama (atau egress statis/private
  endpoint) — lihat keputusan topologi di §14.
- Auth MongoDB tetap aktif walau di jaringan privat, dengan user khusus
  aplikasi yang least-privilege (`readWrite` hanya pada database Yue-AdBlock,
  bukan root/admin). Kredensial hanya di env server (`MONGODB_URI`), tidak
  pernah di client aplikasi atau repo.
- Koneksi jarak jauh wajib TLS (`mongodb+srv` untuk Atlas; untuk self-host
  lintas host gunakan TLS atau tunnel jaringan privat seperti WireGuard/Tailscale).
- GitHub Actions hosted runner **tidak** memegang kredensial MongoDB dan tidak
  connect langsung ke MongoDB; workflow hanya boleh memicu endpoint verifier
  terproteksi lewat HTTPS (§7.3).

Retensi untuk laporan yang ditolak/diragukan perlu dibatasi (usulan: dibersihkan
setelah masa tinjau berakhir), bukan disimpan tanpa batas. Nilai pastinya masih
keputusan terbuka (§14).

### 7.3 Verifier terjadwal

Verifikasi **tidak** dilakukan sinkron di dalam request POST. Job terjadwal
menjalankan script verifikasi dari dalam jaringan privat yang sama dengan
MongoDB (cron pada host server yang menjalankan aplikasi, mengikuti ritme
harian existing). GitHub Actions hanya berperan sebagai pemicu untuk
deployment terpusat: workflow memanggil endpoint verifier terproteksi
`x-sync-key` (pola existing pada `/adblock/sync`) lewat HTTPS, dan proses
server-lah yang mengakses MongoDB serta melakukan fetch/klasifikasi; runner
GitHub tidak diberi `MONGODB_URI` sama sekali:

1. Ambil kandidat `PENDING`, kelompokkan per host.
2. Cross-check terhadap rule tercompile saat ini — host yang sudah terblokir
   global tidak perlu diproses lebih lanjut.
3. Fetch halaman dari proses verifier dengan proteksi SSRF yang ketat:
   - hanya http/https; hostname publik; resolusi DNS dan setiap redirect
     divalidasi ulang;
   - blokir IP privat/loopback/link-local/metadata (169.254.169.254),
     batasi jumlah redirect, timeout, dan ukuran respons;
   - hanya terima konten HTML; tolak respons non-teks.
4. Klasifikasikan ulang di server dengan sinyal yang sama (judul/meta/teks/link,
   CTA transaksional, schema berita, panjang artikel, byline/tanggal).
5. Tentukan verdict dan simpan ringkasan bukti (jenis sinyal, status fetch,
   hash konten) — bukan screenshot/teks halaman secara terbuka.

Hasil realistis yang harus diterima sejak awal: fetch dari IP datacenter
sering diblokir Cloudflare atau tidak menjangkau konten geo Indonesia, sehingga
banyak kandidat berakhir `INCONCLUSIVE`. Untuk itu jalur manual tetap ada —
menyetujui/menolak kandidat dengan mengubah status di store dan/atau mengedit
curated list (§7.4) adalah alur review fase awal. Satu laporan user **tidak**
pernah cukup untuk masuk list global secara otomatis; syarat otomatis adalah
fetch server yang confident.

### 7.4 Export ke list dan publikasi

Domain yang verdict-nya `VERIFIED_JUDOL` dan belum diekspor ditulis job ke file
curated baru `lists/host report-verified.json` (satu baris per host, mengikuti format
`lists/*.json` lain), lalu pipeline existing berjalan. Komponen yang menulis
file ini adalah proses yang memang memiliki akses tulis ke repo; ia menerima
daftar host dari verifier lewat respons endpoint terproteksi (§7.3), bukan
dengan memegang kredensial MongoDB:

- Tambah output di `scripts/sources.json`:
  `{ "file": "host_domains.txt", "metadataKey": "judolDomains",
     "kind": "plain-domains", "upstreams": [],
     "customList": "lists/host report-verified.json" }`
- `sync:rules` men-generate `public/adblock/rules/host_domains.txt` dan
  memperbarui hash/version `judolDomains` di `metadata.json`.
- Workflow auto-commit harus ikut menyertakan `lists/host report-verified.json`
  (workflow saat ini hanya meng-commit rules/metadata).
- Setelah commit ter-push, Vercel redeploy; runtime juga dapat me-refresh
  in-memory melalui `/adblock/sync` existing.

Menghapus host dari curated list adalah jalur rollback: pipeline men-generate
ulang rule tanpa host itu.

---

## 8. Konsumsi client

Mengikuti pola rule remote existing, perubahan di Atomic:

- `StrategyMetadata.RuleMetadata` / `StrategyApi.parseMetadata`: tambah
  `judolDomains`.
- `FilterSyncEngine.resolveRulesToDownload`: petakan `"host_domains.txt"`.
- Loader (`AdBlockEngine`): setelah sync, `host_domains.txt` dari rulesDir
  (fallback asset bila ada) dimuat ke `HostBlocker`/cek host report, dengan rebuild
  dari snapshot terbaru (bukan hanya append) agar penghapusan ikut berlaku.
- `BlockingService.reloadHost reportKeywords()` (dan pembersihan cache verdict)
  dipanggil setelah rule berubah, seperti mekanisme reload keyword existing.

Urutan rilis: server (output + metadata) harus live **sebelum** client yang
mengharapkan key baru dirilis. Client lama mengabaikan key metadata yang tidak
dikenal, sehingga kompatibel mundur.

Setelah tersync, host terverifikasi terblokir pada lapisan hostname sebelum
halaman dimuat — scan konten tidak lagi dibutuhkan untuk host tersebut.

---

## 9. Keamanan, privasi, dan penyalahgunaan

- **Peracunan list:** user anonim bisa melaporkan domain berita/kompetitor.
  Penangkalnya: keputusan server independen (fetch + klasifikasi ulang),
  review manual untuk yang tidak confident, dan tidak ada jalur satu-laporan-jadi-list.
- **SSRF:** verifier adalah satu-satunya komponen yang me-fetch URL kiriman
  publik; semua guard pada §7.3 wajib, termasuk validasi ulang pasca-DNS dan
  tiap hop redirect.
- **MongoDB tidak terekspos publik:** port MongoDB tidak dipublikasikan ke
  internet (jaringan privat satu compose/host, atau access list Atlas tanpa
  `0.0.0.0/0`), auth aktif dengan user least-privilege khusus aplikasi, dan
  `MONGODB_URI` hanya ada di env server. Endpoint admin/verifier dilindungi
  pola `x-sync-key` existing plus rate-limitnya sendiri.
- **Rate-limit server:** endpoint laporan publik dibatasi per hash IP di
  MongoDB (`rate_limits`, §7.1) dengan balasan `429` + `Retry-After`;
  counter in-memory saja tidak cukup karena instance serverless bisa banyak
  dan ephemeral. IP mentah tidak disimpan pada collection laporan.
- **Prompt palsu dari halaman:** prompt harus berupa UI native browser, tidak
  boleh dirender dari konten web.
- **Privasi user:** hanya host+path ringkas dari sesi di mana user secara eksplisit
  memilih "Blokir domain" yang meninggalkan device. Perlu teks pengungkapan pada
  prompt dan/atau toggle di Settings untuk menonaktifkan pengiriman laporan,
  dengan default dijelaskan sebelum implementasi.
- **Tab private:** usulan di §5 — tidak ada keputusan persisten dan tidak ada
  laporan yang keluar dari sesi private.
- **Fetch konten host report oleh verifier:** risiko operasional (hostile content,
  tracking pixel) dimitigasi dengan tidak mengeksekusi JavaScript dari halaman
  target pada verifier fase awal (fetch HTTP statis + parsing), timeout ketat,
  dan proses verifier hanya memegang kredensial MongoDB di dalam jaringan
  privat yang sama — bukan di GitHub Actions runner.

---

## 10. Mode kegagalan dan perilaku yang diharapkan

| Kasus | Perilaku |
|---|---|
| Server/DB tidak terjangkau saat sync | Antrian lokal dipertahankan, blokir lokal tetap berlaku offline. |
| Host dilaporkan banyak user tapi fetch server gagal | `INCONCLUSIVE`, tidak masuk list; menunggu review/manual. |
| Situs berita salah lapor oleh user | Terblokir hanya di device pelapor; server menolak, tidak masuk list global. |
| User mencabut blokir sebelum laporan terkirim | Entri antrian dibatalkan, tidak dikirim. |
| Konten host report hanya di gambar/canvas | Scan teks tidak mendeteksinya (diketahui, di luar fase awal). |
| Halaman berubah setelah terverifikasi menjadi situs bersih | Rollback lewat penghapusan dari curated list pada rilis list berikutnya. |

---

## 11. Rencana rollout

1. **Shadow mode (client):** scan berjalan, skor dan sinyal dicatat sebagai
   statistik lokal/log saja — tidak ada prompt. Kalibrasi threshold terhadap
   halaman host report dan berita nyata.
2. **Fase prompt lokal:** prompt aktif, blokir lokal via mekanisme existing,
   antrian laporan terkirim ke endpoint server dan disimpan di DB.
   Verifier terjadwal berjalan, tetapi publikasi list masih melalui review
   manual (edit curated list).
3. **Fase enrichment:** kandidat confident dari verifier terjadwal diekspor
   otomatis ke `host_domains.txt`; client mulai memuatnya.
4. **Tuning berkelanjutan:** keyword/frasa dan allowlist editorial diperbarui
   lewat pipeline remote existing tanpa rebuild aplikasi.

---

## 12. Rencana pengujian

- **Unit (client):** classifier murni (feature → keputusan) dengan fixture:
  landing host report domain acak, artikel berita razia host report, artikel opini/blog,
  forum diskusi, halaman dengan iklan host report pihak ketiga, halaman login wall.
- **Integrasi:** WebView fixture yang memuat halaman contoh; antrian laporan
  ter-flush saat sync dan hanya terhapus setelah balasan server.
- **Server:** validasi skema POST, dedupe, rate-limit, metadata pipeline
  menghasilkan `host_domains.txt` + hash yang berubah, dan validator SSRF
  menolak host privat/redirect ke IP internal.
- **Regresi:** host host report yang sudah dikenal tetap terblokir pre-load;
  whitelist/static-asset/stylesheet tetap dikecualikan; `shouldSkipOnBack`
  tidak berubah perilaku.

---

## 13. Rincian pekerjaan per repo (untuk tahap implementasi)

Atomic:

- Service scan konten baru (ekstraksi fitur JS + classifier) dan hook di
  `SystemWebViewClient.onPageFinished`, hanya bila adblock aktif dan bukan
  kandidat yang dikecualikan.
- Penyimpanan keputusan prompt, blokir lokal, dan antrian laporan di
  `BrowserSettings`/`SettingsRepository`.
- UI prompt native + halaman blokir + pengelolaan daftar di Adblock Filters.
- `StrategyApi.postHost reportReports` dan drain antrian di `FilterSyncEngine.sync`.
- Parsing dan pemuatan rule `judolDomains` (§8).

Yue-AdBlock:

- Route + controller + service penerimaan laporan (Zod), client MongoDB,
  collection `judol_reports`/`judol_candidates` + index, env `MONGODB_URI`
  (termasuk catatan self-host di `.env.example`/README).
- Rate-limit server berbasis Mongo (`rate_limits` + TTL index) untuk endpoint
  laporan, dan konfigurasi deployment jaringan privat MongoDB (mis.
  docker-compose tanpa port Mongo yang dipublikasikan, user DB
  least-privilege) di dokumentasi self-host.
- Verifier terjadwal dari jaringan privat (pemicu GitHub Actions hanya lewat
  endpoint terproteksi), termasuk ekspor ke `lists/host report-verified.json`.
- Output `host_domains.txt` di `scripts/sources.json`, test endpoint dan
  pipeline, regenerasi OpenAPI/Postman bila mengikuti pola repo.

---

## 14. Keputusan yang masih terbuka

1. Masa retensi laporan yang ditolak/diragukan di MongoDB.
2. Mekanisme blokir lokal: memakai ulang `customAdBlockFilters` existing
   (paling kecil) atau set terpisah khusus host report agar asal-usulnya jelas di UI.
3. Masa berlaku keputusan "Biarkan" (usulan 30 hari) dan apakah prompt
   dibatasi satu kali per host per versi rule.
4. Threshold skor dan lama shadow mode sebelum prompt diaktifkan.
5. Default toggle pengiriman laporan dan redaksi pengungkapannya di prompt/Settings.
6. Alat review manual fase awal: edit curated list di repo vs endpoint admin
   terproteksi (pola `x-sync-key` existing dapat dipakai ulang).
7. Cadence verifier terjadwal (usulan harian mengikuti cron existing).
8. Apakah agregasi "banyak laporan" boleh memengaruhi verdict tanpa identitas
   user — bila ya, diperlukan token instal acak yang di-hash server dan
   konsekuensi privasinya harus diterima secara eksplisit.
9. Topologi production untuk syarat "MongoDB tidak dapat diakses dari luar":
   menempatkan aplikasi + MongoDB dalam satu jaringan privat (mis. VPS +
   docker-compose) adalah bentuk paling lurus memenuhinya. Jika production
   tetap di Vercel + Atlas, egress aplikasi harus dibatasi statis/private
   endpoint — shared/dynamic egress serverless hobby tidak dapat memenuhi
   syarat access-list yang ketat, dan GitHub Actions tidak boleh menjadi
   pengecualian yang membuka MongoDB ke publik.

---

## 15. Kriteria penerimaan desain

- Halaman host report di domain acak (hostname bersih) memicu prompt; artikel berita
  yang membahas host report tidak.
- Blokir lokal berlaku seketika, offline, dan dapat dicabut user.
- Hanya domain yang user blokir yang masuk antrian laporan; pengiriman terjadwal
  mengikuti siklus sync dan aman dari kegagalan jaringan.
- Satu laporan user tidak dapat memasukkan domain ke list global; hanya
  verifikasi server/review yang bisa.
- Domain terverifikasi mencapai semua client lewat pipeline rule existing,
  dan penghapusannya dari list ikut tersync.
- Tidak ada isi halaman, cookie, atau query URL yang meninggalkan device.
- MongoDB tidak memiliki jalur akses masuk dari internet publik (hanya dari
  proses aplikasi/verifier di jaringan privat, dengan kredensial
  least-privilege), dan endpoint laporan membatasi request per IP dengan
  `429` + `Retry-After` tanpa menyimpan IP mentah pada data laporan.
