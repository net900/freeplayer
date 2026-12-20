package cn.freeplayer.mini.core.source

import cn.freeplayer.mini.core.model.PlayRequest
import cn.freeplayer.mini.core.model.SourceException
import cn.freeplayer.mini.core.model.SourceKind
import cn.freeplayer.mini.core.model.SourceRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalJsV2SourceTest {
    @Test
    fun defaultsToLegacyWithoutAnExplicitBinding() = runBlocking {
        var legacyLoaded = false
        val adapter = createLocalJsAdapter(record.copy(credentialJson = ""), null, OkHttpClient(), {
            legacyLoaded = true
            "var __FP_SOURCE = {api:1,id:'legacy',name:'Legacy',capabilities:[],upstream:'https://example.invalid'};"
        }, {})
        try {
            assertTrue(legacyLoaded)
            assertTrue(adapter is LocalJsSource)
            assertEquals("1", adapter.manifest?.protocol)
        } finally {
            adapter.close()
        }
        fails(SourceException.Kind.JS) {
            createLocalJsAdapter(record, null, OkHttpClient(), { script(GET) }, {})
        }
    }

    @Test
    fun onlyDeclaredCatalogOperationsAreAvailable() = runBlocking {
        val adapter = ready(script("return {type:'result',data:{id:'a', title:'A'}};", capabilities = "'detail'"))
        assertEquals(setOf("detail"), adapter.capabilities)
        assertEquals("a", adapter.detail("a").id)
        assertFalse(adapter.account.loggedIn)
        fails(SourceException.Kind.UNSUPPORTED) { adapter.search("a", "", 10) }
        fails(SourceException.Kind.UNSUPPORTED) { adapter.feed("", "", 10, false) }
        fails(SourceException.Kind.UNSUPPORTED) { adapter.play(PlayRequest("a", "episode")) }
    }

    @Test
    fun v2DoesNotFallbackToV1OrAdvertiseOutOfScopeCapabilities() = runBlocking {
        for (bad in listOf(
            "var __FP_SOURCE = {api:1,id:'legacy',name:'Legacy'};",
            script(GET, protocol = "1"),
            script(GET, capabilities = "'detail','local_gateway'"),
            script(GET, capabilities = "'detail','detail'"),
            script(GET, capabilities = ""),
            script(GET).replace("id:'unit'", "id:'other'"),
        )) fails(SourceException.Kind.PARSE) { ready(bad) }
    }

    @Test
    fun sandboxDoesNotExposeJavaOrEvaluateArgumentText() = runBlocking {
        val adapter = ready(script("""
            if (typeof Packages !== 'undefined' || typeof java !== 'undefined' || typeof getClass !== 'undefined' ||
                typeof JavaAdapter !== 'undefined' || typeof load !== 'undefined' || typeof ({}).getClass !== 'undefined') {
                throw new Error('host capability exposed');
            }
            return {type:'result', data:{item_id:args.item_id,title:'literal'}};
        """))
        val literal = "a'); throw new Error('injected'); //\u2028\u2029"
        assertEquals(literal, adapter.detail(literal).id)
    }

    @Test
    fun enforcesExactHttpsOriginPerPluginBeforeTransport() = runBlocking {
        val rejected = listOf(
            "http://hongguo-fixture.invalid/read", "https://other.invalid/read",
            "https://hongguo-fixture.invalid.other.invalid/read", "https://hongguo-fixture.invalid:444/read",
            "https://hongguo-fixture.invalid@other.invalid/read", "https://@hongguo-fixture.invalid/read",
            "https://hongguo-fixture.invalid/read#frag", "https:///hongguo-fixture.invalid/read",
            "https://hongguo-fixture.invalid\\@other.invalid/read", "/read",
        )
        for (url in rejected) {
            val adapter = ready(script(http(url = url)))
            fails(SourceException.Kind.HTTP) { adapter.detail("x") }
        }
        val notOptedIn = ready(script(GET), allowedOrigins = emptySet())
        fails(SourceException.Kind.HTTP) { notOptedIn.detail("x") }
    }

    @Test
    fun rejectsUnsupportedMethodsCredentialHeadersAndHeaderInjection() = runBlocking {
        val attempts = listOf(
            http(method = "PUT"), http(method = "GET", extra = ",body:'text'"),
            http(extra = ",headers:{'AUTHORIZATION':'auth'}"), http(extra = ",headers:{'cOoKiE':'session'}"),
            http(extra = ",headers:{'Proxy-Authorization':'auth'}"), http(extra = ",headers:{Host:'other.invalid'}"),
            http(extra = ",headers:{Accept:'abc\\r\\nCookie: injection'}"),
            http(extra = ",headers:{Accept:'a',accept:'b'}"),
        )
        for (attempt in attempts) {
            val adapter = ready(script(attempt))
            fails(SourceException.Kind.HTTP) { adapter.detail("x") }
        }
    }

    @Test
    fun postGetsOnlyExplicitSafeHeadersAndOpaqueStateRoundTrips() = runBlocking {
        val adapter = ready(script(
            """return {type:'http',request:{method:'POST',url:'$ORIGIN/read',body:'hello',headers:{'Content-Type':'text/plain'}},
                state:{id:args.item_id,nested:[{valid:true}]}};""",
            """if (!state.nested[0].valid || response.status !== 201) throw new Error('response mismatch');
                return {type:'result',data:{id:state.id,title:response.body}};""",
        ), transport = LocalJsV2Transport { request, _, _ ->
            assertEquals("POST", request.method)
            assertEquals("hello", request.body?.toString(Charsets.UTF_8))
            assertEquals(mapOf("content-type" to "text/plain"), request.headers)
            LocalJsV2Response(201, "body\u2028literal")
        })
        assertEquals("", adapter.record.credentialJson)
        val item = adapter.detail("post-id")
        assertEquals("post-id", item.id)
        assertEquals("body\u2028literal", item.title)
    }

    @Test
    fun redirectIsRejectedBeforeResumingAndRealTransportRejectsPilotHost() = runBlocking {
        var calls = 0
        val adapter = ready(script(GET, "throw new Error('resume must not run');"), transport = LocalJsV2Transport { _, _, _ ->
            calls++
            LocalJsV2Response(302, "")
        })
        fails(SourceException.Kind.HTTP) { adapter.detail("x") }
        assertEquals(1, calls)
        val real = ready(script(GET), transport = OkHttpLocalJsV2Transport(OkHttpClient()))
        fails(SourceException.Kind.HTTP) { real.detail("x") }
    }

    @Test
    fun filtersRepeatedCursorAndUsesEpisodeAlias() = runBlocking {
        val adapter = ready(script("""return {type:'result',data:{items:[{episode_id:'ep',index:2,duration_sec:5}],
            has_more:true,next_cursor:'p2'}};"""))
        val first = adapter.episodes("x", "")
        assertTrue(first.hasMore)
        assertEquals("p2", first.next)
        assertEquals("ep", first.episodes.single().id)
        assertEquals(5, first.episodes.single().durationSec)
        assertFalse(adapter.episodes("x", "p2").hasMore)
    }

    @Test
    fun enforcesCumulativeRequestCountAndByteLimits() = runBlocking {
        var calls = 0
        val transport = LocalJsV2Transport { _, _, _ -> calls++; LocalJsV2Response(200, "") }
        val countLimited = ready(script(GET, GET), LocalJsV2Limits(maxRequests = 2), transport)
        fails(SourceException.Kind.PARSE, "request count") { countLimited.detail("x") }
        assertEquals(2, calls)
        calls = 0
        val byteLimited = ready(script(GET, GET), LocalJsV2Limits(requestBytes = 64), transport)
        fails(SourceException.Kind.PARSE, "request byte") { byteLimited.detail("x") }
        assertEquals(1, calls)
    }

    @Test
    fun enforcesCumulativeUtf8ResponseBudgetBeforeResume() = runBlocking {
        val budgets = mutableListOf<Int>()
        val adapter = ready(script(GET, GET), LocalJsV2Limits(responseBytes = 5), LocalJsV2Transport { _, _, bytes ->
            budgets += bytes
            LocalJsV2Response(200, "剧")
        })
        fails(SourceException.Kind.PARSE, "response byte") { adapter.detail("x") }
        assertEquals(listOf(5, 2), budgets)
    }

    @Test
    fun boundsJavaScriptDuringInitializationStartAndResume() = runBlocking {
        val limits = LocalJsV2Limits(jsInstructions = 20_000)
        fails(SourceException.Kind.TIMEOUT, "JavaScript budget") { ready("while (true) {}", limits) }
        val startLoop = ready(script("while (true) {}"), limits)
        fails(SourceException.Kind.TIMEOUT, "JavaScript budget") { startLoop.detail("x") }
        val resumeLoop = ready(script(GET, "while (true) {}"), limits, LocalJsV2Transport { _, _, _ ->
            LocalJsV2Response(200, "")
        })
        fails(SourceException.Kind.TIMEOUT, "JavaScript budget") { resumeLoop.detail("x") }
    }

    @Test
    fun rejectsOversizeScriptAndInvalidOrOversizeSteps() = runBlocking {
        fails(SourceException.Kind.PARSE, "script byte") { ready(script(GET), LocalJsV2Limits(scriptBytes = 32)) }
        val largeStep = ready(script("return {type:'result',data:{items:new Array(9000)}};"))
        fails(SourceException.Kind.PARSE, "too many") { largeStep.search("x", "", 1) }
        val invalidStep = ready(script("return {type:'http',state:[]};"))
        fails(SourceException.Kind.PARSE, "request") { invalidStep.detail("x") }
    }

    @Test
    fun deadlineIncludesTransportAndCancellationPropagates() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val waiting = LocalJsV2Transport { _, _, _ ->
            entered.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }
        val adapter = ready(script(GET), LocalJsV2Limits(totalMillis = 500), waiting)
        fails(SourceException.Kind.TIMEOUT, "deadline") { adapter.detail("x") }
        assertTrue(entered.isCompleted && stopped.isCompleted)

        val cancelEntered = CompletableDeferred<Unit>()
        val cancelStopped = CompletableDeferred<Unit>()
        val cancelAdapter = ready(script(GET), transport = LocalJsV2Transport { _, _, _ ->
            cancelEntered.complete(Unit)
            try { awaitCancellation() } finally { cancelStopped.complete(Unit) }
        })
        val pending = async { cancelAdapter.detail("x") }
        cancelEntered.await()
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled && cancelStopped.isCompleted)
    }

    @Test
    fun playMapsFlatPreferencesAndNeverSendsTranscodeOrCredentials() = runBlocking {
        var calls = 0
        val adapter = ready(script(
            """if (op !== 'play' || args.item_id !== 'item' || args.episode_id !== 'ep' || args.quality !== '720p' ||
                args.max_height !== 720 || !args.prewarm || !args.skip_warm || !args.preview || Object.keys(args).length !== 7)
                throw new Error('unexpected arguments'); $GET""",
            "return {type:'result',data:JSON.parse(response.body)};", capabilities = "'play'",
        ), transport = LocalJsV2Transport { request, _, _ ->
            calls++
            assertTrue(request.headers.isEmpty())
            LocalJsV2Response(200, directResult().put("next_episode_id", "next").put("duration_ms", 55_000).toString())
        })
        val request = PlayRequest("item", "ep", "720p", 720, prewarm = true, skipWarm = true, preview = true)
        fails(SourceException.Kind.UNSUPPORTED) { adapter.play(request.copy(transcode = true)) }
        assertEquals(0, calls)
        val plan = adapter.play(request)
        assertEquals("next", plan.nextEpisodeId)
        assertEquals(55_000L, plan.durationMs)
        assertEquals(1, calls)
        assertEquals("720p", plan.streams.single().label)
    }

    @Test
    fun rejectsProtectedNonDirectAndHeaderBasedPlansBeforePlayerHandoff() = runBlocking {
        val rejected = listOf<(JSONObject, JSONObject) -> Unit>(
            { plan, _ -> plan.getJSONObject("decryption").put("required", true) },
            { plan, _ -> plan.getJSONObject("decryption").put("location", "server") },
            { plan, _ -> plan.remove("decryption") },
            { plan, _ -> plan.put("headers", JSONObject().put("Authorization", "token")) },
            { _, stream -> stream.put("headers", JSONObject().put("Referer", ORIGIN)) },
            { _, stream -> stream.put("key", "secret") },
            { _, stream -> stream.put("protocol", "hls") },
            { _, stream -> stream.put("url", "https://other.invalid/v.mp4") },
            { _, stream -> stream.put("url", "https://hongguo-fixture.invalid:4430/v.mp4") },
            { _, stream -> stream.put("url", "http://hongguo-fixture.invalid/v.mp4") },
            { _, stream -> stream.put("url", "https://user@hongguo-fixture.invalid/v.mp4") },
            { _, stream -> stream.put("url", "https://127.0.0.1/v.mp4") },
            { _, stream -> stream.put("url", "https://localhost/v.mp4") },
            { plan, stream -> plan.getJSONArray("streams").put(JSONObject(stream.toString()).put("relay", true)) },
        )
        val request = PlayRequest("item", "ep")
        val policy = LocalJsV2HttpPolicy(setOf(ORIGIN, "https://127.0.0.1", "https://localhost"))
        for ((index, mutate) in rejected.withIndex()) {
            val plan = directResult()
            mutate(plan, plan.getJSONArray("streams").getJSONObject(0))
            try {
                fails(SourceException.Kind.UNSUPPORTED) { decodeDirectPlay(plan, "unit", request, policy) }
            } catch (e: AssertionError) {
                throw AssertionError("mutation $index was not rejected", e)
            }
        }
    }

    @Test
    fun metadataDomainSuffixAllowsOnlyTheVodFallbackHosts() = runBlocking {
        val policy = LocalJsV2HttpPolicy(setOf(ORIGIN), requestDomains = setOf("snssdk.com"))
        val allowed = JSONObject()
            .put("method", "GET")
            .put("url", "https://vas-lf-x.snssdk.com/video/fplay/1/x?codec_type=3")
        policy.validate(allowed, 64 * 1024)
        val rejected = JSONObject()
            .put("method", "GET")
            .put("url", "https://snssdk.com.evil.invalid/video/fplay/1/x")
        fails(SourceException.Kind.HTTP) { policy.validate(rejected, 64 * 1024) }
    }

    @Test
    fun acceptsHevcAndExplicitClientCencPlans() = runBlocking {
        val request = PlayRequest("item", "ep")
        val policy = LocalJsV2HttpPolicy(setOf(ORIGIN))
        val key = "00112233445566778899aabbccddeeff"
        val plan = directResult()
        plan.getJSONArray("streams").getJSONObject(0).put("codec", "hevc")
        plan.put("decryption", JSONObject()
            .put("location", "client").put("scheme", "cenc-ctr")
            .put("algorithm", "cenc-aes-ctr").put("required", true)
            .put("key_hex", key).put("iv_size", 8)
            .put("kid_hex", "6a3d2507f8818bfefe42e2950002ebeb"))
        val decoded = decodeDirectPlay(plan, "unit", request, policy)
        assertEquals("hevc", decoded.streams.single().codec)
        assertTrue(decoded.decryption.required)
        assertEquals("client", decoded.decryption.location)
        assertEquals("cenc-aes-ctr", decoded.decryption.algorithm)
        assertEquals(key, decoded.decryption.keyHex)
        assertEquals(8, decoded.decryption.ivSize)
        assertEquals("6a3d2507f8818bfefe42e2950002ebeb", decoded.decryption.params["kid_hex"])
        plan.getJSONObject("decryption").put("key_hex", "not-a-key")
        fails(SourceException.Kind.UNSUPPORTED) { decodeDirectPlay(plan, "unit", request, policy) }
    }

    @Test
    fun validatesIdentityAndUsesAbsoluteWholeSecondExpiry() = runBlocking {
        val request = PlayRequest("item", "ep")
        val policy = LocalJsV2HttpPolicy(setOf(ORIGIN))
        val now = 2_000_000_000_000L
        val valid = decodeDirectPlay(directResult().put("expires_at", 2_000_000_001.0), "unit", request, policy, now)
        assertEquals(now + 1_000L, valid.expiryEpochMs())
        assertFalse(valid.isExpired(now, skewMs = 0))
        assertTrue(valid.isExpired(now + 1_000L, skewMs = 0))
        for (key in listOf("source", "item_id", "episode_id")) {
            fails(SourceException.Kind.PARSE) { decodeDirectPlay(directResult().put(key, "wrong"), "unit", request, policy, now) }
        }
        for (expiry in listOf(0, 1.5, "4102444800", 4_102_444_800_000L)) {
            fails(SourceException.Kind.PARSE) { decodeDirectPlay(directResult().put("expires_at", expiry), "unit", request, policy, now) }
        }
        fails(SourceException.Kind.UNSUPPORTED) { decodeDirectPlay(directResult().put("expires_at", 50), "unit", request, policy, now) }
    }

    @Test
    fun largeCloudHistoryPageDoesNotTripProjectionValueLimit() = runBlocking {
        val rows = (1..500).joinToString(",") { i ->
            """{source:'unit',id:'$i',item_id:'$i',type:'series',title:'剧 $i',cover:'https://x/$i.jpg',
                description:'',episode_count:10,badges:[],tags:[],
                extra:{vid:'v$i',vid_index:1,position_sec:1,read_timestamp_ms:1}}"""
        }
        val adapter = ready(
            script(
                "return {type:'result',data:{items:[$rows],has_more:false,next_cursor:'',total:500}};",
                capabilities = "'history'",
            ),
        )
        val page = adapter.history("", 500)
        assertEquals(500, page.items.size)
        assertEquals("500", page.items.last().id)
    }

    private fun directResult() = JSONObject("""
        {"source":"unit","item_id":"item","episode_id":"ep","expires_at":4102444800,
        "decryption":{"location":"none","scheme":"none","required":false},
        "streams":[{"id":"720","protocol":"http","container":"mp4","codec":"h264","mime_type":"video/mp4",
        "url":"$ORIGIN/media/demo.mp4","width":1280.0,"height":720,"quality":"720p"}]}
    """.trimIndent())

    private suspend fun ready(
        js: String,
        limits: LocalJsV2Limits = LocalJsV2Limits(),
        transport: LocalJsV2Transport = LocalJsV2Transport { request, _, _ -> error("Unexpected HTTP ${request.url}") },
        allowedOrigins: Set<String> = setOf(ORIGIN),
    ): LocalJsV2Source = LocalJsV2Source(record, LocalJsV2Plugin(js, allowedOrigins, transport), limits)
        .also { it.init().getOrThrow() }

    private suspend fun fails(kind: SourceException.Kind, message: String? = null, block: suspend () -> Any?) {
        try {
            block()
            throw AssertionError("Expected SourceException $kind")
        } catch (e: SourceException) {
            assertEquals(e.message, kind, e.kind)
            if (message != null) assertTrue(e.message, e.message.contains(message))
        }
    }

    private fun script(
        start: String,
        resume: String = "throw new Error('unexpected resume');",
        protocol: String = "2",
        capabilities: String = "'search','detail','episodes'",
    ): String = """
        var __FP_SOURCE_V2 = {
          manifest:{id:'unit',name:'Unit',protocol:'$protocol',capabilities:[$capabilities]},
          start:function(op,args){ $start },
          resume:function(state,response){ $resume }
        };
    """.trimIndent()

    private fun http(method: String = "GET", url: String = "$ORIGIN/read", extra: String = "") =
        "return {type:'http',request:{method:'$method',url:${JSONObject.quote(url)}$extra},state:{}};"

    private val GET get() = http()

    private companion object {
        const val ORIGIN = "https://hongguo-fixture.invalid"
        val record = SourceRecord("unit", "Unit record", SourceKind.LOCAL_JS, credentialJson = "{\"cookie\":\"private\"}")
    }
}
