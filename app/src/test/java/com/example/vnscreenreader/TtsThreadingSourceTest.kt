package com.example.vnscreenreader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Giữ cấu trúc luồng của giọng đọc: mọi lời gọi sang một đối tượng TextToSpeech (đều là lời gọi binder ĐỒNG BỘ, chờ tiến trình engine) chỉ được chạy trên luồng TTS riêng của kết
 * nối ([com.example.vnscreenreader.core.TtsWorker]) hoặc luồng đóng nền, KHÔNG BAO GIỜ trên luồng chính (cử chỉ → stop) hay luồng xử lý sự kiện (speak), và không bao giờ khi đang giữ
 * khóa trạng thái. Bản cũ gọi thẳng trên các luồng đó nên một engine treo làm đứng cả cử chỉ lẫn giọng đọc cho tới khi khởi động lại máy.
 *
 * Quét mã nguồn (đã bỏ chú thích) như [DirectBootSourceTest]: không ai vô tình đưa lời gọi đồng bộ trở lại.
 */
class TtsThreadingSourceTest {

    private fun mainDir(): File? = listOf(File("src/main"), File("app/src/main")).firstOrNull { it.isDirectory }

    /** Bỏ chú thích khối mở đầu ở đầu dòng (KDoc) và chú thích cuối dòng, giống [DirectBootSourceTest]. */
    private fun stripKotlinComments(text: String): String =
        text.replace(Regex("^[ \\t]*/\\*.*?\\*/", setOf(RegexOption.MULTILINE, RegexOption.DOT_MATCHES_ALL)), "")
            .replace(Regex("(?m)//.*$"), "")

    private fun sources(): Map<String, String> {
        val root = mainDir()?.resolve("java") ?: return emptyMap()
        return root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(root).path.replace(File.separatorChar, '/') to stripKotlinComments(it.readText()) }
    }

    private fun source(name: String): String? = sources().entries.firstOrNull { it.key.substringAfterLast('/') == name }?.value

    /** Thân của một hàm thành viên: từ [anchor] tới dấu đóng ở cột 4 (`\n    }\n`). null nếu không thấy. */
    private fun body(code: String, anchor: String): String? {
        val from = code.indexOf(anchor)
        if (from < 0) return null
        val end = code.indexOf("\n    }\n", from)
        return if (end < 0) null else code.substring(from, end + "\n    }".length)
    }

    /** Khối `{ ... }` bắt đầu ngay sau mỗi lần xuất hiện của [opener] (kết thúc bằng `{`), theo cặp ngoặc; ném lỗi nếu ngoặc không cân. */
    private fun blocksAfter(code: String, opener: String): List<String> {
        require(opener.endsWith("{"))
        val result = mutableListOf<String>()
        var from = code.indexOf(opener)
        while (from >= 0) {
            val open = from + opener.length - 1
            var depth = 0
            var i = open
            while (i < code.length) {
                when (code[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                i++
            }
            assertTrue("ngoặc không cân sau '$opener' tại $from", i < code.length)
            result += code.substring(open, i + 1)
            from = code.indexOf(opener, from + opener.length)
        }
        return result
    }

    private fun voice(): String? = source("VoiceEngine.kt")

    /** Các hàm của một đối tượng TextToSpeech đã nối engine: đều chờ tiến trình engine trả lời qua binder. */
    private val binderCalls = Regex(
        """\.(?:speak|playSilentUtterance|stop|shutdown|setLanguage|setSpeechRate|setPitch|setAudioAttributes|setOnUtteranceProgressListener|""" +
            """setVoice|getVoice|getVoices|getDefaultEngine|getEngines|isLanguageAvailable|getAvailableLanguages|synthesizeToFile|addSpeech|""" +
            """setEngineByPackageName|getFeatures)\(|\.(?:defaultEngine|engines|voices|voice|availableLanguages|language|isSpeaking)\b""",
    )

    @Test
    fun everyCallOnATextToSpeechObjectRunsInsideAWorkerOnlyFunction() {
        val code = voice()
        assumeTrue(code != null)
        val c = code!!
        // Hàm chỉ chạy trên luồng TTS (qua post) hoặc luồng đóng nền.
        val workerOnly = listOf(
            "private fun runSpeak(",
            "private fun configure(",
            "private fun applyLanguage(",
            "private fun standInNow(",
            "private fun shutdownQuietly(",
        )
        // Hàm công khai mà việc gọi engine nằm SAU lệnh post tới luồng TTS của chính nó.
        val postedThenCalls = mapOf(
            "fun updateLanguage() {" to "post(target, \"language\")",
            "fun updateVoice(newRate: Float, newPitch: Float) {" to "post(target, \"voice\")",
            "fun stop() {" to "post(target, \"stop\")",
        )
        val allowedRanges = mutableListOf<IntRange>()
        for (anchor in workerOnly) {
            val from = c.indexOf(anchor)
            val b = body(c, anchor)
            assertTrue("không thấy $anchor", from >= 0 && b != null)
            allowedRanges += from until from + b!!.length
        }
        for ((anchor, postCall) in postedThenCalls) {
            val from = c.indexOf(anchor)
            val b = body(c, anchor)
            assertTrue("không thấy $anchor", from >= 0 && b != null)
            val postAt = b!!.indexOf(postCall)
            assertTrue("$anchor phải xếp việc cho luồng TTS bằng $postCall", postAt >= 0)
            allowedRanges += (from + postAt) until from + b.length // chỉ phần SAU lệnh post
        }
        val offenders = binderCalls.findAll(c).filter { m -> allowedRanges.none { m.range.first in it } }.map { m ->
            val line = c.substring(0, m.range.first).count { it == '\n' } + 1
            "dòng ~$line: ${m.value}"
        }.toList()
        assertTrue("Lời gọi TextToSpeech ngoài luồng TTS (sẽ chặn luồng gọi khi engine treo): $offenders", offenders.isEmpty())
        // Bài phải thật sự thấy các lời gọi (nếu không, biểu thức chính quy hỏng và bài đúng một cách vô nghĩa).
        assertTrue("không thấy lời gọi engine nào: biểu thức hỏng", binderCalls.findAll(c).count() >= 10)
    }

    @Test
    fun theWorkerOnlyFunctionsAreReachedOnlyFromWorkerTasks() {
        val code = voice()
        assumeTrue(code != null)
        val c = code!!
        // Mỗi hàm chỉ-luồng-TTS phải có đúng các nơi gọi dưới đây và không nơi nào khác.
        fun callsOf(name: String) = Regex("""(?<![\w.])$name\(""").findAll(c).map { it.range.first }.toList()
        fun inside(position: Int, anchor: String): Boolean {
            val from = c.indexOf(anchor)
            val b = body(c, anchor) ?: return false
            return position in from until from + b.length
        }

        // runSpeak: duy nhất một nơi gọi, trong khối post(target, "speak").
        val runSpeak = callsOf("runSpeak").filter { !c.startsWith("private fun runSpeak(", it - "private fun ".length) }
        assertEquals("runSpeak chỉ được gọi một chỗ", 1, runSpeak.size)
        assertTrue("runSpeak phải gọi trong post(target, \"speak\")", c.substring(maxOf(0, runSpeak[0] - 80), runSpeak[0]).contains("post(target, \"speak\")"))

        // handleInit: chỉ từ onInit, trong post(target, "init").
        val handleInit = callsOf("handleInit").filter { !c.startsWith("private fun handleInit(", it - "private fun ".length) }
        assertEquals(1, handleInit.size)
        assertTrue(c.substring(maxOf(0, handleInit[0] - 60), handleInit[0]).contains("post(target, \"init\")"))

        // configure: chỉ từ handleInit; standInNow: chỉ từ handleInit.
        val configure = callsOf("configure").filter { !c.startsWith("private fun configure(", it - "private fun ".length) }
        assertEquals(1, configure.size)
        assertTrue("configure chỉ được gọi từ handleInit", inside(configure[0], "private fun handleInit("))
        val standIn = callsOf("standInNow").filter { !c.startsWith("private fun standInNow(", it - "private fun ".length) }
        assertEquals(1, standIn.size)
        assertTrue("standInNow chỉ được gọi từ handleInit", inside(standIn[0], "private fun handleInit("))

        // applyLanguage: từ configure và từ khối post(target, "language") của updateLanguage.
        val apply = callsOf("applyLanguage").filter { !c.startsWith("private fun applyLanguage(", it - "private fun ".length) }
        assertEquals(2, apply.size)
        assertEquals(1, apply.count { inside(it, "private fun configure(") })
        assertEquals(1, apply.count { inside(it, "fun updateLanguage() {") })
    }

    @Test
    fun theTextToSpeechObjectIsOnlyCreatedInsideTheCreateTaskOfTheConnection() {
        val code = voice()
        assumeTrue(code != null)
        val c = code!!
        val creates = Regex("""\bTextToSpeech\(appContext""").findAll(c).map { it.range.first }.toList()
        assertEquals("hai dạng: engine mặc định và engine theo gói", 2, creates.size)
        val block = blocksAfter(c, "post(created, \"create\") {").single()
        val start = c.indexOf(block)
        for (at in creates) assertTrue("TextToSpeech(...) phải nằm trong post(created, \"create\")", at in start until start + block.length)
        // Constructor chạy đồng bộ binder; kết nối đã bị bỏ trong lúc đó thì engine vừa tạo phải được đóng, không rò.
        assertTrue(block.contains("created.attach(engine)"))
        assertTrue(block.contains("shutdownQuietly(engine)"))
    }

    @Test
    fun noTextToSpeechCallIsMadeWhileHoldingTheStateLock() {
        val code = voice()
        assumeTrue(code != null)
        val blocks = blocksAfter(code!!, "synchronized(lock) {")
        assertTrue("không thấy khối khóa nào: bài hỏng", blocks.size >= 15)
        for (block in blocks) {
            val hit = binderCalls.find(block)
            assertTrue("khối synchronized(lock) không được gọi TextToSpeech: ${hit?.value} trong\n$block", hit == null)
            assertFalse("không chờ luồng khác khi đang giữ khóa", Regex("""\.(?:await|join|get)\(""").containsMatchIn(block))
            assertFalse("không xếp việc blocking khi đang giữ khóa", block.contains("Thread.sleep"))
        }
        // Việc đóng/bỏ kết nối (retire → abandon, shutdownQuietly) cũng ở NGOÀI khóa: hàm đó chạy ở luồng nền/không chờ, nhưng giữ khóa quá lâu vẫn chặn luồng chính.
        for (block in blocks) assertFalse("shutdownQuietly phải ở ngoài khóa", block.contains("shutdownQuietly("))
    }

    @Test
    fun theEngineNeverBlocksItsCallers() {
        val code = voice()
        assumeTrue(code != null)
        val c = code!!
        for (forbidden in listOf("Thread.sleep", "runBlocking", ".join(", ".await(", "Object.wait", ".wait(", "CountDownLatch", "Future<", ".get(1", "LockSupport")) {
            assertFalse("VoiceEngine không được dùng $forbidden (nơi gọi không bao giờ chờ)", c.contains(forbidden))
        }
        // speak() không gọi engine, chỉ đăng ký rồi xếp việc.
        val speak = body(c, "fun speak(rawText: String")
        assertTrue("không thấy speak()", speak != null)
        assertTrue(speak!!.contains("post(target, \"speak\")"))
        assertTrue("speak() phải đăng ký các đoạn TRƯỚC khi xếp việc để isSpeaking thấy câu ngay", speak.indexOf("pending.register(") in 0 until speak.indexOf("post(target, \"speak\")"))
        assertFalse(speak.contains("engine.speak(") || speak.contains(".playSilentUtterance("))
        // stop() tăng epoch và dọn trạng thái TRƯỚC khi xếp lệnh dừng: câu đang chờ xếp bị bỏ ngay cả khi luồng TTS đang kẹt.
        val stop = requireNotNull(body(c, "fun stop() {")) { "không thấy stop()" }
        assertTrue(stop.indexOf("stopEpoch.incrementAndGet()") in 0 until stop.indexOf("post(target, \"stop\")"))
        assertTrue(stop.indexOf("resetSpeechState()") in 0 until stop.indexOf("post(target, \"stop\")"))
    }

    @Test
    fun aFailedInitMarksTheEngineNotReadyAndDropsTheDeadConnection() {
        val code = voice()
        assumeTrue(code != null)
        val failed = body(code!!, "private fun onInitFailed(")
        assertTrue("không thấy onInitFailed", failed != null)
        // Lỗi cũ: để ready = true trong khi engine đã null, nên mọi câu sau đó bị nuốt im lặng (không câu nào được đọc, không lỗi nào được ghi).
        val firstBlock = blocksAfter(failed!!, "synchronized(lock) {").firstOrNull { it.contains("link = null") }
        assertTrue("onInitFailed phải gỡ kết nối hỏng khỏi link dưới khóa", firstBlock != null)
        assertTrue(firstBlock!!.contains("ready = false"))
        assertTrue("kết quả muộn của kết nối cũ không được đụng kết nối mới", firstBlock.contains("link !== target"))
        assertTrue("kết nối hỏng phải bị bỏ", failed.contains("shutdownQuietly(target.retire())"))
    }

    @Test
    fun everyConnectionStartsNotReadyAndTheLateCallbacksOfTheOldOnesAreIgnored() {
        val code = voice()
        assumeTrue(code != null)
        val c = code!!
        val connect = body(c, "private fun connect() {")
        assertTrue("không thấy connect()", connect != null)
        val first = blocksAfter(connect!!, "synchronized(lock) {").first()
        assertTrue(first.contains("link = fresh"))
        assertTrue("kết nối mới chưa khởi tạo xong nên chưa sẵn sàng", first.contains("ready = false"))
        assertTrue("kết nối cũ bị thay phải bị đóng", connect.contains("shutdownQuietly(previous?.retire())"))
        assertTrue("đếm nhịp canh cho kết nối mới", connect.contains("armHealth()"))
        assertTrue(connect.contains("detector.reset("))
        // Khởi tạo xong chỉ tính cho kết nối hiện hành.
        val init = body(c, "private fun handleInit(")
        assertTrue(init != null && init.contains("if (!isCurrent(target)) return"))
        // Mọi callback tiến độ của TTS bỏ qua kết nối cũ.
        val listener = body(c, "private fun listenerFor(")
        assertTrue("không thấy listenerFor", listener != null)
        assertEquals("onDone, hai onError và onStop đều kiểm tra kết nối", 4, Regex("""if \(!isCurrent\(target\)\) return""").findAll(listener!!).count())
        assertTrue("onStart cũng kiểm tra", listener.contains("utteranceId == null || !isCurrent(target)"))
        // Phục hồi vì ERROR_SERVICE chỉ tính cho đúng kết nối đã báo lỗi.
        assertTrue(listener.contains("recover(\"onError ERROR_SERVICE\", null, null, target)"))
    }

    @Test
    fun recoveryRetiresTheOldConnectionAndReconnectsOnTheMainThread() {
        val code = voice()
        assumeTrue(code != null)
        val recover = body(code!!, "private fun recover(")
        assertTrue("không thấy recover", recover != null)
        assertTrue(recover!!.contains("shutdownQuietly(old?.retire())"))
        assertTrue(recover.contains("mainHandler.post { connect() }"))
        assertTrue("chỉ kết nối đã báo sự cố mới được phục hồi", recover.contains("if (from != null && link !== from) return false"))
        assertTrue("phục hồi tuân theo chính sách giới hạn", recover.contains("recovery.tryAcquire("))
        assertTrue("phục hồi phải dọn trạng thái đọc dở", recover.contains("resetSpeechState()"))
    }

    @Test
    fun theHealthTickHasItsOwnHandlerSoReconnectPathsCannotCancelIt() {
        val code = voice()
        assumeTrue(code != null)
        val c = code!!
        // Các đường nối lại gọi mainHandler.removeCallbacksAndMessages(null) để bỏ lần thử đã hẹn giờ; nhịp canh mà nằm trên mainHandler thì bị xóa theo và engine treo sẽ không ai canh.
        assertEquals(1, Regex("""healthHandler\.postDelayed\(healthTick""").findAll(c).count())
        assertFalse(c.contains("mainHandler.postDelayed(healthTick"))
        assertFalse(c.contains("mainHandler.post(healthTick"))
        val arm = body(c, "private fun armHealth() {")
        assertTrue(arm != null && arm.contains("healthTicking.compareAndSet(false, true)"))
        // Hạ cờ TRƯỚC khi kiểm tra để việc mới xếp trong lúc kiểm tra bật lại nhịp.
        val tick = requireNotNull(body(c, "private fun onHealthTick() {")) { "không thấy onHealthTick" }
        assertTrue(tick.indexOf("healthTicking.set(false)") in 0 until tick.indexOf("checkHealth()"))
        assertTrue("lỗi ngoài ý muốn khi canh không được làm dừng nhịp", tick.contains("catch (e: RuntimeException)") && tick.contains("true"))
        // Mọi việc xếp cho luồng TTS đều bật nhịp canh.
        val post = body(c, "private fun post(target: Link, label: String, action: () -> Unit): Boolean {")
        assertTrue(post != null && post.contains("armHealth()"))
        // Chỉ shutdown() dọn healthHandler; chỉ ba nơi dọn mainHandler (mở khóa, khởi động xong còn khóa, đóng).
        assertEquals(1, Regex("""healthHandler\.removeCallbacksAndMessages\(null\)""").findAll(c).count())
        assertTrue(body(c, "fun shutdown() {")!!.contains("healthHandler.removeCallbacksAndMessages(null)"))
        assertEquals(3, Regex("""mainHandler\.removeCallbacksAndMessages\(null\)""").findAll(c).count())
    }

    @Test
    fun theHealthCheckActsOnEveryVerdictThroughThePolicy() {
        val code = voice()
        assumeTrue(code != null)
        val check = body(code!!, "private fun checkHealth(): Boolean {")
        assertTrue("không thấy checkHealth", check != null)
        val c = check!!
        assertTrue("quyết định nằm ở chính sách thuần có kiểm thử, không viết tay", c.contains("TtsHealthPolicy.assess("))
        assertTrue(c.contains("TtsHealthPolicy.keepWatching("))
        assertTrue(c.contains("detector.verdict("))
        for (action in listOf("WORKER_STUCK", "INIT_TIMEOUT", "START_STALLED", "PLAY_OVERRUN")) {
            assertTrue("checkHealth không xử lý $action", c.contains("TtsHealthPolicy.Action.$action"))
        }
        // Treo lúc khởi tạo tính 2 lần hỏng (rơi về engine mặc định sớm hơn); treo lúc đọc thì nối lại và dãn hạn lần sau.
        assertTrue(c.contains("onInitFailed(target, INIT_TIMEOUT_STATUS, weight = 2)"))
        assertTrue(c.contains("detector.noteStallRecovery()"))
        // Đọc lại câu đang dở bằng engine mới (nếu không người dùng mất đúng câu họ cần nghe).
        assertTrue(c.contains("recover(\"luồng TTS kẹt ở"))
        assertTrue(c.contains("lost?.text"))
        // Mọi kết luận đều để lại dấu trong nhật ký chẩn đoán kèm ngăn xếp luồng kẹt.
        assertTrue(c.contains("Diag.log(\"TTS\")"))
        assertTrue(c.contains("DiagFormat.frames("))
    }

    @Test
    fun theEnginesWrapperNeverTouchesTextToSpeechDirectly() {
        val speech = source("SpeechEngine.kt")
        assumeTrue(speech != null)
        // SpeechEngine (ghép một hoặc hai VoiceEngine) chạy trên luồng xử lý sự kiện và luồng chính: nó chỉ nói chuyện với VoiceEngine không chặn, không bao giờ với TextToSpeech.
        assertFalse(speech!!.contains("TextToSpeech"))
        assertFalse(speech.contains("android.speech.tts"))
    }

    @Test
    fun onlyTheVoiceEngineUsesTheTextToSpeechClass() {
        val all = sources()
        assumeTrue(all.isNotEmpty())
        val users = all.filter { (path, code) ->
            path.substringAfterLast('/') != "VoiceEngine.kt" && Regex("""\bTextToSpeech\b""").containsMatchIn(code)
        }.keys
        // Các tệp này chỉ được dùng hằng/hàm tĩnh hoặc truy vấn danh sách engine (không phải một kết nối TextToSpeech sống); xem từng chỗ trước khi thêm vào đây.
        val allowed = setOf(
            "com/example/vnscreenreader/core/TtsEngines.kt", // truy vấn danh sách dịch vụ TTS bằng PackageManager (hằng TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            "com/example/vnscreenreader/ui/VoiceScreen.kt", // mở màn hình cài dữ liệu giọng (hằng TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
        )
        val unexpected = users.filter { it !in allowed }
        assertTrue("Chỉ VoiceEngine được dựng/gọi TextToSpeech; tệp khác dùng nó: $unexpected", unexpected.isEmpty())
        for ((path, code) in all) {
            if (path.substringAfterLast('/') == "VoiceEngine.kt") continue
            assertFalse("$path tự dựng TextToSpeech (phải đi qua VoiceEngine)", Regex("""\bTextToSpeech\(""").containsMatchIn(code))
        }
    }

    // ---- Canh luồng và nhật ký ----

    @Test
    fun theSessionWatchesTheMainAndProcessingThreadsOnlyWhileDiagnosticsAreOnAndStopsOnClose() {
        val code = source("ReaderSession.kt")
        assumeTrue(code != null)
        val c = code!!
        val verbosity = requireNotNull(body(c, "private fun applyVerbosity() {")) { "không thấy applyVerbosity" }
        // Công tắc nhật ký phải được áp TRƯỚC khi đồng bộ bộ canh (syncStallWatches đọc Diag.enabled).
        assertTrue(verbosity.indexOf("Diag.enabled = settings.diagnosticsEnabled") in 0 until verbosity.indexOf("syncStallWatches()"))
        val sync = body(c, "private fun syncStallWatches() {")
        assertTrue("không thấy syncStallWatches", sync != null)
        assertTrue(sync!!.contains("closed.get() || !Diag.enabled"))
        for (watch in listOf("mainWatch", "processingWatch")) {
            assertEquals("$watch bật đúng một chỗ", 1, Regex("""$watch\.start\(\)""").findAll(sync).count())
            assertEquals("$watch tắt đúng một chỗ trong sync", 1, Regex("""$watch\.stop\(\)""").findAll(sync).count())
        }
        val close = body(c, "fun close() {")
        assertTrue("không thấy close()", close != null)
        assertTrue("đóng phiên phải dừng cả hai bộ canh", close!!.contains("mainWatch.stop()") && close.contains("processingWatch.stop()"))
        // Luồng chính được canh bằng một Handler riêng; luồng xử lý canh bằng chính bộ điều phối của phiên (đúng luồng chạy speak).
        assertTrue(c.contains("ping = { beat -> watchHandler.post(beat) }"))
        assertTrue(c.contains("scope.launch { beat.run() }"))
        assertTrue(c.contains("ThreadStacks.describe(Looper.getMainLooper().thread)"))
        assertTrue(c.contains("ThreadStacks.busyDefaultWorkers()"))
        assertEquals("cả hai ghi thẻ STALL", 2, Regex("""report = \{ line -> Diag\.log\("STALL"\) \{ line \} \}""").findAll(c).count())
    }

    @Test
    fun theDiagnosticFileKeepsASeparateEventsFileAndTheCopyButtonUsesIt() {
        val diag = source("DiagLog.kt")
        val screen = source("LogScreen.kt")
        assumeTrue(diag != null && screen != null)
        assertTrue("Diag.init phải gắn cả tệp sự kiện", diag!!.contains("channel.attachIfAbsent(events = { DiagFile(eventsFileFor(file), EVENTS_MAX_BYTES) }) { DiagFile(file) }"))
        // Nút chép phải dùng bản gộp (đoạn mới nhất + dòng quan trọng cũ), không chỉ đoạn cuối: đoạn cuối toàn dòng cử chỉ đã từng làm mất dòng khởi động/giọng đọc.
        assertTrue(screen!!.contains("Diag.textForCopy(DIAG_COPY_MAX_CHARS)"))
        assertFalse(screen.contains("Diag.text(DIAG_COPY_MAX_CHARS)"))
        // Xóa nhật ký xóa cả tệp sự kiện.
        val diagObject = diag.substring(diag.indexOf("object Diag {"))
        val clear = body(diagObject, "    fun clear() {")
        assertTrue("không thấy Diag.clear()", clear != null)
        assertTrue(clear!!.contains("channel.file()?.clear()") && clear.contains("channel.eventsFile()?.clear()"))
    }

    @Test
    fun theProcessRecordsWhyItsPredecessorDiedWithoutSlowingStartup() {
        val app = source("VnApplication.kt")
        val exits = source("ExitReasons.kt")
        assumeTrue(app != null && exits != null)
        val created = app!!.indexOf("BootTrace.mark(this, \"APP\") { \"created\" }")
        val exitLog = app.indexOf("ExitReasonLog.logRecent(this)")
        assertTrue(created >= 0 && exitLog > created)
        assertTrue("đọc lý do kết thúc trước bước chuyển dữ liệu (bước đầu tiên có thể hỏng)", exitLog < app.indexOf("DeviceStorage.migrate(this)"))
        // Hỏi hệ thống ở luồng nền riêng (daemon): lời gọi này có thể chậm và không được làm chậm onCreate.
        val e = exits!!
        val logRecent = body(e, "    fun logRecent(context: Context) {")
        assertTrue(logRecent != null)
        assertTrue(logRecent!!.contains("Thread({ logNow(app) }, \"vn-exit-log\")"))
        assertTrue(logRecent.contains("isDaemon = true"))
        assertFalse(logRecent.contains("getHistoricalProcessExitReasons"))
        val logNow = body(e, "    private fun logNow(app: Context) {")
        assertTrue(logNow != null && logNow.contains("getHistoricalProcessExitReasons("))
        assertEquals("chỉ một nơi gọi API hệ thống", 1, Regex("""getHistoricalProcessExitReasons\(""").findAll(e).count())
        assertTrue("không bao giờ ném lỗi ra khỏi luồng nền", logNow!!.contains("catch (e: RuntimeException)") && logNow.contains("catch (e: java.io.IOException)"))
        // Tệp mốc nằm cạnh tệp nhật ký (bộ nhớ bảo vệ theo thiết bị: mở được cả lúc máy còn khóa).
        assertTrue(logNow.contains("DeviceStorage.diagFile(app)"))
    }

    @Test
    fun theTtsWorkerOnlyCatchesRuntimeExceptionsSoRealErrorsAreNotSwallowed() {
        val worker = source("TtsWorker.kt")
        assumeTrue(worker != null)
        val w = worker!!
        assertTrue(w.contains("catch (e: RuntimeException)"))
        assertFalse("Error nặng (hết bộ nhớ...) không bị nuốt", w.contains("catch (e: Throwable)") || w.contains("catch (e: Error)"))
        // Không giữ khóa trạng thái khi chạy lệnh của người dùng (lệnh có thể kẹt vô hạn).
        val loop = body(w, "    private fun loop() {")
        assertTrue(loop != null)
        val action = loop!!.indexOf("task.action()")
        assertTrue(action > 0)
        for (block in blocksAfter(loop, "synchronized(stateLock) {")) {
            assertFalse("task.action() không được chạy trong synchronized(stateLock)", block.contains("task.action()"))
        }
    }
}
