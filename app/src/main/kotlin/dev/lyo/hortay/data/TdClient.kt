package dev.lyo.hortay.data

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.R
import dev.lyo.hortay.data.proxy.FileProxyCarryOverStore
import dev.lyo.hortay.data.proxy.ProxyPoolCarryOver
import dev.lyo.hortay.data.proxy.ProxyPoolEpoch
import dev.lyo.hortay.data.record.TdSessionRecorder
import dev.lyo.hortay.data.record.TdTap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Thin Kotlin wrapper around TDLib's [Client].
 *
 * The native client is event-driven — every call to [send] returns asynchronously through a
 * [Client.ResultHandler]. We bridge that to coroutines via [suspendCancellableCoroutine] so the
 * UI layer can simply write `client.send(query)` and `await` the result.
 */
class TdClient private constructor(
    private val context: Context,
    private val apiId: Int,
    private val apiHash: String,
    private val settings: SettingsStore,
) : TdSender {

    private val strings: StringResolver = ApplicationStringResolver(context)


    // Logging handler: a throwing fire-and-forget launch here must not crash the process
    // (same last-resort net as AppGraph.appScope).
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Log.e(TAG, "uncaught in TdClient scope", e) },
    )

    // Debug-only traffic tap (see [TdSessionRecorder]); always null in beta and release.
    private val tap: TdTap? = if (BuildConfig.DEBUG) TdSessionRecorder.startIfRequested(context, scope) else null
    private val tapIds = AtomicLong()

    private val _authStage = MutableStateFlow<AuthStage>(AuthStage.Loading)
    val authStage: StateFlow<AuthStage> = _authStage.asStateFlow()

    /**
     * Transient errors from in-flight auth submits (PHONE_NUMBER_INVALID, FLOOD_WAIT_X,
     * PHONE_CODE_INVALID, PASSWORD_HASH_INVALID…). Kept *separate* from [authStage] so a
     * rejected code doesn't blow the user back to a blank screen — they stay on the same
     * form with their input intact and an inline supporting-text error. UI clears it via
     * [clearAuthError] when the user starts retyping.
     */
    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    /**
     * Fires when the user explicitly logs out (TDLib emits
     * [TdApi.AuthorizationStateLoggingOut]). Subscribers — wired in
     * [HortayApp]'s graph — wipe per-account caches (PostsRepository feed,
     * MessageMapper resolvers, MediaCache slots, on-disk timeline snapshot,
     * MigrationStore proposal flag, etc.) before TDLib's spawnClient
     * rebuilds a fresh native client. This keeps account A's cached data
     * from leaking into account B if the user signs into a different
     * Telegram account afterward. Not emitted when the client that logs out never reached
     * Ready (an unfinished sign-in has no account data; see the `LoggingOut` branch).
     *
     * SharedFlow with replay=0, extraBufferCapacity=1 + DROP_OLDEST, emitted via
     * tryEmit from the auth-state handler so the JNI-driven dispatcher never
     * suspends. The buffer only absorbs a slow EXISTING subscriber; with replay=0
     * there is NO replay to late subscribers — an emission with nobody collecting
     * is dropped. That is safe only because [AppGraph] binds
     * [dev.lyo.hortay.data.AccountSession] to this flow during graph construction,
     * before TDLib can reach a logout. A new consumer must subscribe at graph build
     * too (or register through `AppGraph.session.onEnd`), never lazily.
     */
    private val _loggedOut = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val loggedOut: SharedFlow<Unit> = _loggedOut.asSharedFlow()

    /**
     * Requested with every [loggedOut] emission and completed by `AccountSession` once its
     * wipe finished; `AuthStage.Ready` waits for it (see [LogoutBarrier]). Backed by a durable
     * marker in `noBackupFilesDir` so a wipe cut off by process death is finished on the next
     * start ([LogoutCleanupMarker]); the directory is resolved lazily, off the main thread.
     */
    val logoutBarrier = LogoutBarrier(
        FileLogoutCleanupMarker { java.io.File(context.noBackupFilesDir, FileLogoutCleanupMarker.FILE_NAME) },
    )

    /**
     * The proxy pool carried across a logout, which destroys TDLib's database and the pool
     * with it — see [ProxyPoolCarryOver]. Captured in [logOut] and on
     * [TdApi.AuthorizationStateLoggingOut]; re-added to the next client before its
     * [TdApi.SetTdlibParameters]. [dev.lyo.hortay.data.proxy.ProxyRepository] feeds it the
     * pool it loads.
     */
    val proxyCarryOver = ProxyPoolCarryOver(
        FileProxyCarryOverStore { java.io.File(context.noBackupFilesDir, FileProxyCarryOverStore.FILE_NAME) },
    )

    /** Deletes a signed-out account's downloads, which TDLib's own logout leaves behind. */
    private val filesPurge = TdlibFilesPurge { context.filesDir.resolve(FILES_DIR) }

    private val _proxyPoolEpoch = MutableStateFlow(ProxyPoolEpoch(generation = 0, reconciled = false))

    /**
     * Whether the current native client's proxy pool can be read yet: unreconciled from
     * [spawnClient] until that client's [TdApi.SetTdlibParameters] (with the carried pool
     * re-added in front of it) was answered. [dev.lyo.hortay.data.proxy.ProxyRepository] holds
     * the app's HTTPS in between instead of routing by the dead client's pool.
     */
    val proxyPoolEpoch: StateFlow<ProxyPoolEpoch> = _proxyPoolEpoch.asStateFlow()

    /**
     * Guards the [_authStage] writes of the auth consumer and of [cancelAuth], together with
     * [phoneReentry] and [tdAuthState].
     */
    private val stageLock = Any()

    /** TDLib's latest authorization state for the current client; read by [cancelAuth]. */
    @Volatile
    private var tdAuthState: TdApi.AuthorizationState? = null

    /**
     * Set by [cancelAuth] while TDLib still waits for a code, password, … : the phone form is
     * shown on top of that state, and TDLib accepts a new `setAuthenticationPhoneNumber` there.
     * Cleared by the next authorization state TDLib reports.
     */
    @Volatile
    private var phoneReentry = false

    /**
     * Per native client: whether it reported an unauthorised waiting state (phone, code,
     * password, …) and whether it reached [TdApi.AuthorizationStateReady]. A client that waited
     * for sign-in and never got there had no account, so its `LoggingOut` owes no account wipe.
     */
    @Volatile
    private var clientAwaitedSignIn = false

    @Volatile
    private var clientReachedReady = false

    private val _connection = MutableStateFlow(ConnectionStatus.Connecting)
    /**
     * Mirrors TDLib's [TdApi.UpdateConnectionState]. The UI uses this to render a top
     * banner ("З'єднання…", "Оновлення…", "Очікує мережі"), so transient hiccups during
     * a long roam or a Wi-Fi handoff have a visible explanation instead of an apparently
     * frozen feed.
     */
    val connection: StateFlow<ConnectionStatus> = _connection.asStateFlow()

    /** Makes [loadMe]'s "is this still its account" check and the write one step against a logout. */
    private val meLock = Any()
    private val _me = MutableStateFlow<TdApi.User?>(null)
    /**
     * Authenticated user, populated lazily on [TdApi.AuthorizationStateReady] via
     * [TdApi.GetMe] and kept in sync afterwards through [TdApi.UpdateUser] events
     * for the self user-id (so name / phone / username edits made in the official
     * client surface here without a manual refresh). Cleared back to `null` on
     * logout so a new account doesn't briefly inherit the previous one's hero.
     *
     * Profile UI ([SettingsScreen]) renders a TG-style header from this flow.
     * Null is a render-nothing signal — pre-Ready cold starts and guest mode
     * both see `null` and skip the hero block.
     */
    val me: StateFlow<TdApi.User?> = _me.asStateFlow()

    // Last phone number the user tried — kept so AuthorizationStateWaitCode can display
    // the right number even when we no longer optimistically pre-set WaitCode.
    @Volatile
    private var lastAttemptedPhone: String = ""

    // Two-stage update pipeline. The JNI callback runs on a TDLib worker thread
    // outside any coroutine context, so it can't call MutableSharedFlow.emit (which
    // suspends). Two earlier designs both had real problems:
    //   • scope.launch { emit } from the callback — each event spawns its own
    //     coroutine, so identical-fileId UpdateFile bursts could deliver out of
    //     order and combined with a SUSPEND buffer caused races where MediaCache
    //     saw completion-before-progress.
    //   • tryEmit + a 256-slot SharedFlow — preserved order but silently dropped
    //     events on the cold-start burst (login emits thousands of UpdateNewChat /
    //     UpdateChatLastMessage / UpdateUser, far more than any reasonable buffer).
    //
    // The fix: an UNLIMITED Channel in front of the SharedFlow. The JNI callback
    // does a non-suspending trySend on the channel (which never fails on an
    // unlimited buffer); a single consumer coroutine drains it and emits to the
    // SharedFlow with proper backpressure-aware suspend semantics. FIFO is
    // guaranteed by the channel, the SharedFlow keeps its modest 64-slot buffer
    // because it now only buffers the *gap* between consumer reads, not the
    // entire login burst.
    //
    // Each update carries the generation of the client that sent it, for [updateFence].
    private val incoming = Channel<Pair<Int, TdApi.Update>>(Channel.UNLIMITED)
    private val updateFence = UpdateFence()
    private val _updates = MutableSharedFlow<TdApi.Update>(extraBufferCapacity = 64)
    override val updates: SharedFlow<TdApi.Update> = _updates.asSharedFlow()

    // Auth-state serialisation. [handleUpdate] runs on the TDLib JNI worker
    // thread. Dispatching each [TdApi.UpdateAuthorizationState] via its own
    // `scope.launch { onAuthState(...) }` put every auth transition on the
    // multi-threaded Default dispatcher with NO ordering guarantee — a
    // LoggingOut could execute before the Ready it superseded, or WaitCode
    // before WaitPhone, leaving [_authStage] on the wrong screen. Route them
    // through an UNLIMITED Channel drained by a single consumer coroutine
    // (same idiom as [incoming] above): the non-suspending trySend on the JNI
    // thread preserves arrival order, and the lone consumer processes each
    // state to completion — [onAuthState]'s suspend `send`s included — before
    // taking the next. The auth update still ALSO flows through [incoming] to
    // the [updates] SharedFlow for external subscribers; this channel only
    // serialises TdClient's own internal handling.
    private val authStates = Channel<TdApi.AuthorizationState>(Channel.UNLIMITED)

    init {
        scope.launch {
            for ((generation, update) in incoming) {
                if (updateFence.admits(update, generation)) _updates.emit(update)
            }
        }
        scope.launch {
            for (state in authStates) {
                onAuthState(state)
            }
        }
    }

    /**
     * Reassigned by [spawnClient] on every `AuthorizationStateClosed` (the auth consumer
     * coroutine) and read by [sendRaw] from whatever thread the caller runs on. Volatile so
     * a send after a respawn sees the fresh native handle, not the closed one, which would
     * block that caller forever.
     */
    @Volatile
    private lateinit var client: Client

    /**
     * Completed by the start thread once the native library is loaded, TDLib's log sink is
     * configured and the first [client] exists. [send] awaits it before touching [client], so
     * a request issued while the library is still loading (proxy setup, the guest feed's
     * proxy probe, an early tap) waits instead of hitting an uninitialised handle. Every
     * other read of [client] happens on the auth consumer or TDLib's own callback, both of
     * which only run after the first client delivered an update.
     */
    private val started = CompletableDeferred<Unit>()
    private val startRequested = AtomicBoolean(false)

    /**
     * The global FLOOD_WAIT gate every networked [send] waits on — see [FloodGate] for the
     * semantics (monotonic deadline, `max` registration, reset wakes waiters).
     */
    private val floodGate = FloodGate(
        nowMs = { SystemClock.elapsedRealtime() },
        log = { Log.w(TAG, it) },
    )

    /**
     * Monotonic-ms ([SystemClock.elapsedRealtime]) deadline of the FLOOD_WAIT gate; `0` means
     * "no gate". Exposed so [ui.main.ConnectionBanner] can surface a long throttle.
     */
    val floodWaitUntilMs: StateFlow<Long> = floodGate.untilMs

    /**
     * Bumped by [spawnClient] after every new native [client]. A networked [send] captures it
     * before the FLOOD_WAIT gate and checks it after: a waiter woken by the gate reset in the
     * `AuthorizationStateClosed` branch belongs to the session that just died, and must not
     * dispatch its request to the freshly spawned client (unauthorised, or a different
     * account after a logout). It fails with [CLIENT_CLOSED_CODE] instead.
     */
    @Volatile
    private var clientGeneration = 0

    /**
     * Every networked [TdApi.GetChatHistory] this client sent in the server's per-account
     * budget window, recorded by [send]. Background history fetchers wait below a ceiling
     * here so user-driven loads keep their share — see [HistoryRequestWindow].
     */
    val historyWindow = HistoryRequestWindow()

    /**
     * Load TDLib and create the native client on a dedicated thread, then complete [started].
     *
     * Not on the caller's thread: [start] runs from `Application.onCreate` on the main
     * thread, and the first touch of [Client] runs its static initialiser, which
     * `System.loadLibrary`s the ~23 MB libtdjni.so — a measurable slice of every cold start,
     * including the guest notify worker's background wakes. The UI already tolerates a late
     * client: [authStage] starts at [AuthStage.Loading] and MainActivity holds the splash
     * until routing is known.
     *
     * A plain thread, not [scope]: a failure here (a missing or broken native library) must
     * still crash the process as it did on the main thread, not vanish into [scope]'s
     * logging exception handler and leave every [send] waiting on [started] forever.
     */
    fun start() {
        if (!startRequested.compareAndSet(false, true)) return
        Thread({
            try {
                startNative()
                started.complete(Unit)
            } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                started.completeExceptionally(t)
                throw t
            }
        }, "tdlib-start").start()
    }

    private fun startNative() {
        // Configure TDLib's native logging BEFORE spawning the client.
        //
        // TDLib's default sink is stdout, which on Android disappears into
        // /dev/null — making non-zero LOG_VERBOSITY useless and leaving any
        // TDLib-internal complaint invisible during development. The TDLib
        // README explicitly recommends calling SetLogStream during startup
        // to redirect output somewhere you can read.
        //
        //   • Debug: rotating file under filesDir/td-logs/. 5 MB cap, picked up
        //     when crash-investigating. redirectStderr=true also catches the
        //     handful of low-level prints that TDLib still does outside its
        //     normal log pipeline (during early startup, mostly).
        //   • Release: LogStreamEmpty() — TDLib doesn't open a file handle at
        //     all. Combined with LOG_VERBOSITY=0 (fatal-only) this means zero
        //     log I/O on the hot path in production.
        runCatching {
            val stream: TdApi.LogStream = if (BuildConfig.DEBUG) {
                val logsDir = context.filesDir.resolve("td-logs").apply { mkdirs() }
                TdApi.LogStreamFile(
                    logsDir.resolve("td.log").absolutePath,
                    /* maxFileSize */ 5L * 1024 * 1024,
                    /* redirectStderr */ true,
                )
            } else {
                TdApi.LogStreamEmpty()
            }
            Client.execute(TdApi.SetLogStream(stream))
        }.onFailure { Log.w(TAG, "SetLogStream failed", it) }
        Client.execute(TdApi.SetLogVerbosityLevel(LOG_VERBOSITY))
        spawnClient()
    }

    /**
     * Create (or recreate) the underlying native [Client]. After a successful logout TDLib
     * walks the authorization state machine to [TdApi.AuthorizationStateClosed] and tears
     * down the native handle — any further `send()` against it would block forever. The
     * canonical recovery per TDLib docs is to spin up a fresh native client which then
     * re-emits [TdApi.AuthorizationStateWaitTdlibParameters] from scratch and the auth
     * loop runs again. We call this once on first [start] and once more on every Closed.
     */
    private fun spawnClient() {
        // Captured, not read in the callback: updates can arrive before the bump below.
        val generation = clientGeneration + 1
        client = Client.create({ obj ->
            if (obj is TdApi.Update) {
                tap?.onUpdate(obj)
                handleUpdate(obj)
                // trySend on an UNLIMITED Channel never fails — order is preserved by
                // the channel, the consumer coroutine handles SharedFlow backpressure.
                incoming.trySend(generation to obj)
            }
        }, null, null)
        // After the assignment: a gate waiter that sees the new generation must also see the
        // new [client] (both volatile, written in this order).
        clientGeneration = generation
        synchronized(stageLock) {
            tdAuthState = null
            phoneReentry = false
        }
        clientAwaitedSignIn = false
        clientReachedReady = false
        _proxyPoolEpoch.value = ProxyPoolEpoch(generation = clientGeneration, reconciled = false)
    }

    private fun handleUpdate(update: TdApi.Update) {
        when (update) {
            // trySend on the UNLIMITED [authStates] channel never fails and never
            // suspends — safe on the JNI thread. The single consumer coroutine
            // drains it in FIFO order so auth transitions can't reorder.
            is TdApi.UpdateAuthorizationState -> authStates.trySend(update.authorizationState)
            is TdApi.UpdateConnectionState -> _connection.value = update.state.toStatus()
            is TdApi.UpdateUser -> {
                // Keep [me] live when the official client edits the self user
                // (display name, username, phone-number formatting, isPremium
                // toggle from a fresh subscription, etc.). UpdateUser fires for
                // every contact / chat author, so the hot path is "not me, skip".
                // One atomic step: a logout clearing [_me] on the auth consumer
                // must not be undone from this thread.
                _me.update { current -> if (current?.id == update.user.id) update.user else current }
            }
            else -> Unit
        }
    }

    private fun TdApi.ConnectionState.toStatus(): ConnectionStatus = when (this) {
        is TdApi.ConnectionStateReady -> ConnectionStatus.Ready
        is TdApi.ConnectionStateConnecting -> ConnectionStatus.Connecting
        is TdApi.ConnectionStateConnectingToProxy -> ConnectionStatus.Connecting
        is TdApi.ConnectionStateUpdating -> ConnectionStatus.Updating
        is TdApi.ConnectionStateWaitingForNetwork -> ConnectionStatus.WaitingForNetwork
        else -> ConnectionStatus.Connecting
    }

    /**
     * The stage TDLib's own state maps to. Written only by [onAuthState]; dropped while
     * [phoneReentry] shows the phone form over that state (see [cancelAuth]).
     */
    private var tdStage: AuthStage
        get() = _authStage.value
        set(value) = synchronized(stageLock) {
            if (!phoneReentry) _authStage.value = value
        }

    private suspend fun onAuthState(state: TdApi.AuthorizationState) {
        // A new state supersedes an earlier "Change number" over the previous one.
        synchronized(stageLock) {
            tdAuthState = state
            phoneReentry = false
        }
        if (state.isSignInWait()) clientAwaitedSignIn = true
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                val params = TdApi.SetTdlibParameters().apply {
                    useTestDc = false
                    databaseDirectory = context.filesDir.resolve("tdlib").absolutePath
                    filesDirectory = context.filesDir.resolve(FILES_DIR).absolutePath
                    useFileDatabase = true
                    useChatInfoDatabase = true
                    useMessageDatabase = true
                    useSecretChats = false
                    apiId = this@TdClient.apiId
                    apiHash = this@TdClient.apiHash
                    // Follow the app's resolved locale so server-localized payloads
                    // (country names, MTProto error messages where applicable) match
                    // what the rest of the UI shows. Falls back to "en" because the
                    // default fallback resource bundle is English.
                    systemLanguageCode = java.util.Locale.getDefault().language.ifBlank { "en" }
                    deviceModel = android.os.Build.MODEL
                    systemVersion = "Android ${android.os.Build.VERSION.RELEASE}"
                    applicationVersion = BuildConfig.VERSION_NAME
                }
                // A logout destroyed the previous client's proxy pool with its database. Put it
                // back BEFORE the parameters: TDLib queues proxy requests sent before
                // initialisation and runs them before it opens any connection, so this client
                // never dials Telegram directly (see [ProxyPoolCarryOver]).
                // [enqueue] touches [client] directly: the first client's update can arrive
                // before [start] finished assigning it.
                if (!started.isCompleted) started.await()
                val restores = runCatching { proxyCarryOver.restoreRequests() }.getOrDefault(emptyList())
                    .map { enqueue(it) }
                // The last moment the directory belongs to nobody: the previous client is
                // closed, and this one opens it with the parameters below.
                withContext(Dispatchers.IO) { filesPurge.detach() }
                scope.launch(Dispatchers.IO) { filesPurge.deleteDetached() }
                // Failure here is unrecoverable from inside the auth loop — bad apiId/apiHash,
                // unwritable database directory, etc. Surface a stage the UI can render
                // ("Збій конфігурації…") instead of leaving the user on Loading forever,
                // which is what the bare `send(params)` used to do (TdException would bubble
                // into scope.launch's SupervisorJob and get silently swallowed).
                val ok = runCatching { send(params) }
                    .onFailure { err ->
                        if (err is CancellationException) throw err
                        Log.e(TAG, "SetTdlibParameters failed", err)
                        tdStage = AuthStage.Error(
                            strings.getString(R.string.auth_err_init_failure),
                            resolvedInTelegram = false,
                        )
                    }
                    .isSuccess
                // Dropped once answered, whatever the answer (a proxy TDLib refused would be
                // refused again); kept when the client never initialised, for the next start.
                if (restores.isNotEmpty() && ok) {
                    withTimeoutOrNull(SEND_TIMEOUT_MS) { restores.forEach { it.await() } }
                    runCatching { proxyCarryOver.restored() }
                }
                _proxyPoolEpoch.value = ProxyPoolEpoch(generation = clientGeneration, reconciled = true)
                if (ok) applyReadOnlyClientOptions()
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> tdStage = AuthStage.WaitPhone
            is TdApi.AuthorizationStateWaitCode -> {
                val info = state.codeInfo
                // Prefer TDLib's normalized phone (with proper formatting); fall back to the
                // raw input if TDLib didn't echo one.
                val phone = info.phoneNumber.orEmpty().ifBlank { lastAttemptedPhone }
                tdStage = AuthStage.WaitCode(
                    phoneNumber = phone,
                    codeLength = info.type.numericLength() ?: DEFAULT_CODE_LENGTH,
                    channelLabel = info.type.toLabel(strings, phone),
                    nextChannelLabel = info.nextType?.toLabel(strings, phone),
                    resendAvailableInSec = info.timeout,
                    isNumeric = info.type.isNumeric(),
                    deliveredInApp = info.type is TdApi.AuthenticationCodeTypeTelegramMessage,
                )
            }
            is TdApi.AuthorizationStateWaitPassword -> tdStage =
                AuthStage.WaitPassword(
                    hint = state.passwordHint.orEmpty(),
                    hasRecoveryEmail = state.hasRecoveryEmailAddress,
                    recoveryEmailPattern = state.recoveryEmailAddressPattern.orEmpty(),
                )
            is TdApi.AuthorizationStateReady -> {
                clientReachedReady = true
                // A logout's wipe may still be running (the new client spawns right after
                // Closed): publishing Ready now would start the next account's collectors
                // under it. Suspends only this auth-state consumer, so later states keep order.
                if (!logoutBarrier.awaitIdle()) Log.w(TAG, "Logout cleanup still running; going Ready anyway")
                tdStage = AuthStage.Ready
                // [maybeOptimizeStorage] is NOT called here: [StorageOptimizer] owns the
                // trigger, so two parallel walks can't race on cold start.

                // Resolve the authenticated user for the Profile hero block. The
                // subsequent [TdApi.UpdateUser] events for the self user-id keep
                // [_me] live without a re-fetch.
                val generation = clientGeneration
                scope.launch { loadMe(generation) }
            }
            is TdApi.AuthorizationStateLoggingOut -> {
                tdStage = AuthStage.Loading
                val hasAccount = !clientAwaitedSignIn || clientReachedReady
                synchronized(meLock) {
                    // Before the logout is announced below, so no update of this account
                    // follows its wipe.
                    if (hasAccount) updateFence.close(clientGeneration)
                    // Drop the hero user before any UI recompose so a logout that
                    // races with a Settings recomposition can't briefly render the
                    // outgoing account's name / avatar on top of the loading state.
                    _me.value = null
                }
                // TDLib is about to destroy its database and the proxy pool in it. [logOut]
                // already captured a fresh copy; a logout TDLib started itself (the session
                // was terminated elsewhere) falls back to the pool last loaded.
                runCatching { proxyCarryOver.captureIfNone() }
                    .onFailure { Log.w(TAG, "couldn't keep the proxy pool", it) }
                // A client that waited for a sign-in and never reached Ready had no account:
                // there is nothing to wipe, and wiping would erase guest-mode data (the post
                // archive among it) with no sign-out ever shown. Only a fallback [cancelAuth]
                // gets here that way; a client restored mid-logout reports no wait first.
                if (!hasAccount) {
                    Log.i(TAG, "Logging out of an unfinished sign-in; no account data to wipe")
                    return
                }
                // Logout of an account: signal AppGraph to wipe per-account
                // in-memory caches + the on-disk timeline snapshot BEFORE
                // TDLib's eventual Closed → spawnClient races create a fresh
                // session that could otherwise read stale state. tryEmit on a
                // BUFFERED+DROP_OLDEST flow is non-suspending and never fails.
                // request() first: it writes the durable cleanup marker synchronously, so a
                // process killed between here and the end of the wipe still owes it on the
                // next start (TDLib's own database is gone by then and won't re-announce it).
                logoutBarrier.request()
                withContext(Dispatchers.IO) { filesPurge.request() }
                _loggedOut.tryEmit(Unit)
            }
            is TdApi.AuthorizationStateClosing -> tdStage = AuthStage.Loading
            is TdApi.AuthorizationStateClosed -> {
                // Native client is dead at this point; respawn so TDLib re-emits
                // WaitTdlibParameters and the user lands on a fresh phone form instead
                // of staring at an indefinite spinner. Stays in Loading until the new
                // client emits its first auth state.
                tdStage = AuthStage.Loading
                lastAttemptedPhone = ""
                // The FLOOD_WAIT deadline was earned by the client that just died (and, after
                // a logout, by the outgoing account). The fresh client starts with no known
                // sanction; leaving the gate armed would silently stall the next sign-in's
                // auth RPCs for up to FloodGate.FLOOD_WAIT_CAP_SECONDS. A real sanction on the new
                // session re-arms it on the first 420/429.
                //
                // Spawn BEFORE the reset: the reset wakes every gate waiter at once, and each
                // must already see the bumped [clientGeneration] so it fails with
                // CLIENT_CLOSED_CODE instead of dispatching to the dead (or the fresh) client.
                spawnClient()
                floodGate.reset()
            }
            // States we don't have dedicated UI for yet — surface a clear message instead
            // of silently leaving the user on a Loading spinner forever. Telegram now
            // commonly requires email-2FA on first sign-in, so WaitEmail* hits real users.
            is TdApi.AuthorizationStateWaitEmailAddress,
            is TdApi.AuthorizationStateWaitEmailCode -> tdStage =
                AuthStage.Error(strings.getString(R.string.auth_err_email_required))
            is TdApi.AuthorizationStateWaitRegistration -> tdStage =
                AuthStage.Error(strings.getString(R.string.auth_err_phone_unregistered))
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> tdStage =
                AuthStage.Error(strings.getString(R.string.auth_err_other_device))
            // TDLib emits this when sign-in requires a Telegram Premium purchase to
            // continue (a server-side rule for some fresh accounts / regions). The
            // purchase has to go through the official client's in-app billing — we
            // can't complete it ourselves. Surface that explicitly so the user isn't
            // left on a blank Loading.
            is TdApi.AuthorizationStateWaitPremiumPurchase -> tdStage =
                AuthStage.Error(strings.getString(R.string.auth_err_premium_required))
            else -> Unit
        }
    }

    /**
     * Fills [_me] for the client of [generation]. TDLib answers `getMe` from its own store;
     * retried because nothing else would ask again this session, and everything keyed on the
     * account (its bookmarks, Premium features) stays off without it. An answer that outlived
     * its account is dropped.
     */
    private suspend fun loadMe(generation: Int) {
        repeat(ME_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(ME_RETRY_DELAY_MS * attempt)
            if (clientGeneration != generation || updateFence.isClosed(generation)) return
            val user = runCatching { send(TdApi.GetMe()) }
                .warnUnlessCancelled(TAG, "getMe")
                .getOrNull() ?: return@repeat
            synchronized(meLock) {
                if (clientGeneration == generation && !updateFence.isClosed(generation)) _me.value = user
            }
            return
        }
    }

    /** A state in which TDLib waits for the reader to sign in (phone, code, password, …). */
    private fun TdApi.AuthorizationState.isSignInWait(): Boolean = when (this) {
        is TdApi.AuthorizationStateWaitPhoneNumber,
        is TdApi.AuthorizationStateWaitCode,
        is TdApi.AuthorizationStateWaitPassword,
        is TdApi.AuthorizationStateWaitRegistration,
        is TdApi.AuthorizationStateWaitEmailAddress,
        is TdApi.AuthorizationStateWaitEmailCode,
        is TdApi.AuthorizationStateWaitPremiumPurchase,
        is TdApi.AuthorizationStateWaitOtherDeviceConfirmation,
        -> true
        else -> false
    }

    /**
     * Read-only-client tuning. Sent ONCE in [AuthorizationStateWaitTdlibParameters]
     * right after the parameters land — before any user-driven traffic (LoadChats,
     * OpenChat, etc.). TDLib persists these in its option store, so we don't need
     * to re-send on every foreground transition (the previous shape lived in
     * [TdLifecycleBridge.goOnline] and ran on every cold-start storm window,
     * racing the very RPCs they were meant to optimise).
     *
     *   • `disable_top_chats=true` — Hortay never surfaces "frequently
     *     contacted users" or top-chats UI. Per maintainer guidance in
     *     tdlib/td#669: *"If your application is read-only and doesn't show
     *     top chats, set this to true."*
     *   • `notification_group_count_max=0` — TDLib otherwise reserves buffer
     *     slots for grouped local notifications, which Hortay does not
     *     produce (we don't run TDLib's notification subsystem at all).
     *
     * Best-effort: a failure here doesn't break the client, just leaves a
     * default that costs marginal extra resources.
     */
    private suspend fun applyReadOnlyClientOptions() {
        runCatching {
            send(TdApi.SetOption("disable_top_chats", TdApi.OptionValueBoolean(true)))
        }.warnUnlessCancelled(TAG, "disable_top_chats")
        runCatching {
            send(TdApi.SetOption("notification_group_count_max", TdApi.OptionValueInteger(0L)))
        }.warnUnlessCancelled(TAG, "notification_group_count_max")
    }

    fun clearAuthError() {
        _authError.value = null
    }

    suspend fun submitPhone(phone: String) {
        // Don't pre-set WaitCode optimistically — on rejection (PHONE_NUMBER_INVALID,
        // FLOOD_WAIT, BANNED…) the user used to land on an empty code screen forever
        // because the exception was silently swallowed by the caller's scope.launch and
        // we never bounced back. TDLib will emit AuthorizationStateWaitCode itself on
        // success, which onAuthState turns into AuthStage.WaitCode(lastAttemptedPhone).
        // Only remember a non-blank phone: a stray/blank submit would fail
        // SetAuthenticationPhoneNumber anyway (no WaitCode follows), so storing it
        // would only risk clobbering a previously-good fallback that a WaitCode from
        // an earlier in-flight submit might still need to display.
        if (phone.isNotBlank()) lastAttemptedPhone = phone
        _authError.value = null
        runCatching { send(TdApi.SetAuthenticationPhoneNumber(phone, null)) }
            .reportAuthFailure()
    }

    suspend fun submitCode(code: String) {
        _authError.value = null
        runCatching { send(TdApi.CheckAuthenticationCode(code)) }
            .reportAuthFailure()
    }

    suspend fun submitPassword(password: String) {
        _authError.value = null
        runCatching { send(TdApi.CheckAuthenticationPassword(password)) }
            .reportAuthFailure()
    }

    /**
     * 2FA password-recovery flow, step 1 of 2: ask Telegram to email a recovery
     * code to the recovery address registered on the account. Only valid while
     * the auth state is [TdApi.AuthorizationStateWaitPassword] AND the account
     * has a confirmed recovery email — UI gates the call on
     * [AuthStage.WaitPassword.hasRecoveryEmail]. TDLib responds with an error
     * for accounts without recovery email and we surface that via [authError].
     */
    suspend fun requestPasswordRecovery() {
        _authError.value = null
        runCatching { send(TdApi.RequestAuthenticationPasswordRecovery()) }
            .reportAuthFailure()
    }

    /**
     * 2FA password-recovery flow, step 2 of 2: submit the code Telegram emailed.
     * On success TDLib advances auth past [WaitPassword]; on failure (wrong code,
     * expired) the failure surfaces through [authError] and the UI keeps the
     * password screen up so the user can re-enter the password normally.
     */
    suspend fun recoverPassword(recoveryCode: String) {
        _authError.value = null
        runCatching {
            send(
                TdApi.RecoverAuthenticationPassword(
                    recoveryCode,
                    /* newPassword */ null,
                    /* newHint */ null,
                ),
            )
        }.reportAuthFailure()
    }

    /**
     * Ask Telegram to deliver the login code through the next channel in its sequence
     * (e.g. SMS after the in-app code). Only valid while we're in WaitCode — TDLib will
     * reject otherwise and the error is surfaced through [authError] like any other
     * transient failure.
     */
    suspend fun resendCode() {
        _authError.value = null
        runCatching { send(TdApi.ResendAuthenticationCode(null)) }
            .reportAuthFailure()
    }

    /**
     * Drop the current half-finished auth attempt and go back to the phone form ("Change
     * number", Back on the code / password step, Retry on a sign-in requirement).
     *
     * NOT a logout. `logOut` destroys TDLib's whole database — the proxy pool in it too, so the
     * respawned client dialled Telegram directly — and was reported as `LoggingOut`, which ran
     * the account wipe (a guest reader's post archive among it) for an account that never
     * existed. TDLib instead accepts `setAuthenticationPhoneNumber` again from the code,
     * password, registration, e-mail and Premium-purchase states while no auth query is in
     * flight (`AuthManager::set_phone_number`), so the phone form is shown over that state
     * ([phoneReentry]) and the next submit starts the new attempt; the next state TDLib
     * reports replaces it. A submit while a code check is still in flight is refused by TDLib
     * and shows as an ordinary auth error.
     *
     * The two waiting states without that way back keep the old logout, which [onAuthState]
     * then treats as the end of an unfinished sign-in (no account wipe) and [logOut] keeps the
     * proxy pool across. Past the sign-in (Ready, logging out) it does nothing.
     */
    suspend fun cancelAuth() {
        _authError.value = null
        val needsLogOut = synchronized(stageLock) {
            when (tdAuthState) {
                is TdApi.AuthorizationStateWaitPhoneNumber -> {
                    _authStage.value = AuthStage.WaitPhone
                    false
                }
                is TdApi.AuthorizationStateWaitCode,
                is TdApi.AuthorizationStateWaitPassword,
                is TdApi.AuthorizationStateWaitRegistration,
                is TdApi.AuthorizationStateWaitEmailAddress,
                is TdApi.AuthorizationStateWaitEmailCode,
                is TdApi.AuthorizationStateWaitPremiumPurchase,
                -> {
                    phoneReentry = true
                    _authStage.value = AuthStage.WaitPhone
                    false
                }
                // A QR confirmation (which the app never starts) takes no phone number.
                is TdApi.AuthorizationStateWaitOtherDeviceConfirmation -> true
                // Parameters that failed to apply: TDLib has no database open to lose and
                // refuses `logOut` before initialisation; sent as before, as the error's Retry.
                is TdApi.AuthorizationStateWaitTdlibParameters -> {
                    scope.launch { runCatching { send(TdApi.LogOut()) } }
                    false
                }
                // Ready, logging out, closing: the attempt is already over — a tap racing a
                // finished sign-in must not sign the new account out.
                else -> false
            }
        }
        if (needsLogOut) logOut()
    }

    /**
     * Auth submit calls run on the AuthScreen's `rememberCoroutineScope` — when TDLib
     * succeeds, the screen recomposes (because AuthStage flips), the scope leaves
     * composition and any in-flight coroutine cancels with a `LeftCompositionCancellation`
     * subtype of [kotlinx.coroutines.CancellationException]. That's a normal lifecycle
     * event, not an error to surface; surfacing it produced a misleading red banner with
     * "rememberCoroutineScope left the composition" right after a successful login.
     *
     * Real failures get translated from raw TDLib codes (PHONE_CODE_INVALID, FLOOD_WAIT_42…)
     * into Ukrainian phrasing the user can act on, then routed to [_authError] so the
     * current form stays mounted and shows the message inline.
     */
    private fun Result<*>.reportAuthFailure() {
        onFailure { err ->
            if (err is kotlinx.coroutines.CancellationException) return@onFailure
            _authError.value = friendlyAuthErrorMessage(strings, err)
        }
    }

    /**
     * Sign out. TDLib destroys its database, the proxy pool with it, so the pool is captured
     * first ([ProxyPoolCarryOver]) and re-added to the next client before it connects.
     * `getProxies` and `logOut` are local requests and skip the FLOOD_WAIT gate.
     */
    suspend fun logOut() {
        val pool = runCatching { send(TdApi.GetProxies()).proxies?.toList() }
            .getOrElse { if (it is CancellationException) throw it else null }
        withContext(Dispatchers.IO) {
            runCatching { proxyCarryOver.capture(pool) }
                .onFailure { Log.w(TAG, "couldn't keep the proxy pool", it) }
        }
        runCatching { send(TdApi.LogOut()) }.onFailure { err ->
            // Refused: the database stays, and a copy left behind would put back, on the next
            // start, a proxy removed in the meantime. A timeout may still be logging out.
            if (err is TdException && err.code != SEND_TIMEOUT_CODE) {
                withContext(Dispatchers.IO) { runCatching { proxyCarryOver.restored() } }
            }
        }
    }

    /**
     * Hand [query] to the native client at once, without awaiting the answer, so requests
     * issued one after another in one coroutine reach TDLib in that order (a suspending [send]
     * could not be followed by another before its answer). For local requests only: no
     * FLOOD_WAIT gate, no timeout, no tap.
     */
    private fun enqueue(query: TdApi.Function<*>): CompletableDeferred<TdApi.Object> {
        val answer = CompletableDeferred<TdApi.Object>()
        client.send(query) { result -> answer.complete(result) }
        return answer
    }

    /**
     * Suspend-style wrapper around [Client.send]. Wraps three cross-cutting concerns
     * around the bare JNI call:
     *
     *   • **FLOOD_WAIT throttle.** Before sending, await any outstanding rate-limit
     *     deadline set by a prior 420. After the call, if TDLib hands us back a
     *     420, parse the retry-after seconds out of the message and push the
     *     deadline forward. We do NOT auto-retry — the failed call still throws
     *     and the caller decides; all we guarantee is that the *next* send waits.
     *     Offline requests ([isOfflineRequest]) skip the gate: they never reach the
     *     server, so a FLOOD_WAIT penalty must not freeze cache-served reads. A
     *     networked request whose wait outlived its native client (logout / close resets
     *     the gate) fails with [CLIENT_CLOSED_CODE] instead of reaching the new client.
     *   • Result/error translation into [TdException], same as before.
     *   • **Defense-in-depth timeout.** [withTimeoutOrNull] guards against a hung JNI
     *     callback (daemon livelock / native crash mid-call) leaking a permanently
     *     suspended coroutine. A timeout is reported as a [TdException] with
     *     [SEND_TIMEOUT_CODE] — NOT as the raw `TimeoutCancellationException`, which is a
     *     [CancellationException] subtype: every `warnUnlessCancelled` / `if (err is
     *     CancellationException) throw err` site would rethrow it as if the caller had
     *     been cancelled, silently killing long-lived consumer loops after one offline
     *     minute. [TdApi.SetTdlibParameters] is exempt — a database migration after a
     *     TDLib upgrade can legitimately exceed the ceiling.
     */
    override suspend fun <T : TdApi.Object> send(query: TdApi.Function<T>): T {
        // A no-op once the native client exists; before that, waits out the library load
        // that [start] runs off the main thread.
        if (!started.isCompleted) started.await()
        if (isOfflineRequest(query)) return dispatch(query)
        val generation = clientGeneration
        floodGate.await()
        checkSameClient(generation)
        return dispatch(query)
    }

    /**
     * [TdSender.sendBuilt]: the FLOOD_WAIT gate is awaited BEFORE [build] runs, so the request
     * reflects state at dispatch time, not at the start of a minutes-long wait. The built query
     * then goes through the same [dispatch] as [send] without awaiting the gate a second time.
     * If a 420 / 429 re-armed the gate between the gate opening and [build] returning, the
     * built query is dropped and the loop waits again and rebuilds — sending it would walk into
     * the new flood window ([FloodGate.awaitThenBuild]).
     */
    override suspend fun <T : TdApi.Object> sendBuilt(build: () -> TdApi.Function<T>): T {
        if (!started.isCompleted) started.await()
        val generation = clientGeneration
        val query = floodGate.awaitThenBuild {
            checkSameClient(generation)
            build()
        }
        return dispatch(query)
    }

    /**
     * Fail a networked request whose FLOOD_WAIT wait outlived the native client it was issued
     * against — see [clientGeneration]. A [TdException], never a `CancellationException`, so
     * long-lived consumer loops that rethrow cancellation keep running.
     */
    private fun checkSameClient(generation: Int) {
        if (clientGeneration != generation) {
            throw TdException(CLIENT_CLOSED_CODE, "CLIENT_CLOSED")
        }
    }

    /**
     * The post-gate half of [send] / [sendBuilt]: history-window bookkeeping, the
     * defense-in-depth timeout and FLOOD_WAIT registration. Never awaits the gate itself.
     */
    private suspend fun <T : TdApi.Object> dispatch(query: TdApi.Function<T>): T {
        // Counted here, past the gate, so every caller lands in the window without
        // per-call-site bookkeeping. `onlyLocal` reads never reach the server.
        if (query is TdApi.GetChatHistory && !query.onlyLocal) historyWindow.record()
        return try {
            if (query is TdApi.SetTdlibParameters) {
                sendRaw(query)
            } else {
                withTimeoutOrNull(SEND_TIMEOUT_MS) { sendRaw(query) }
                    ?: throw TdException(SEND_TIMEOUT_CODE, "SEND_TIMEOUT ${query.javaClass.simpleName}")
            }
        } catch (e: TdException) {
            // TDLib hands us back rate-limit errors under two distinct codes
            // depending on which protocol layer answered:
            //   • 420 FLOOD_WAIT_<n>      — legacy MTProto, message text is
            //                                "FLOOD_WAIT_42".
            //   • 429 Too Many Requests   — newer translated layer, message text
            //                                is "Too Many Requests: retry after 42".
            // The original implementation gated only on 420 — a real bug surfaced
            // by live logcat: a `prefetchHistory` call hit a 429 with retry-after
            // 31, the gate was never armed, and every subsequent send (including
            // the user's interactive comments tap) blew through to TDLib in the
            // FLOOD window, getting served the same 429 over and over until TG
            // released the rate-limit. Treating both codes as flood-wait keeps
            // the gate honest regardless of which layer answered.
            if (isFloodWaitCode(e.code)) floodGate.register(e.message.orEmpty())
            throw e
        }
    }

    private suspend fun <T : TdApi.Object> sendRaw(query: TdApi.Function<T>): T =
        suspendCancellableCoroutine { cont ->
            val tapId = tapIds.incrementAndGet()
            tap?.onRequest(tapId, query)
            client.send(query) { result ->
                tap?.onResponse(tapId, result)
                if (result is TdApi.Error) {
                    // Arm the gate HERE, on the TDLib callback thread, before resuming:
                    // a 420/429 that lands after the waiting coroutine was cancelled (or
                    // after the send timeout fired) is delivered only to a dead
                    // continuation, so the catch in [dispatch] never sees it and the next
                    // request walks straight into the flood window. [FloodGate.register]
                    // is thread-safe (CAS `update` on a StateFlow, no coroutine state);
                    // the catch in [dispatch] re-registering the same deadline is a no-op
                    // through the `max`.
                    if (isFloodWaitCode(result.code)) floodGate.register(result.message.orEmpty())
                    cont.resumeWith(Result.failure(TdException(result.code, result.message)))
                } else {
                    @Suppress("UNCHECKED_CAST")
                    cont.resume(result as T)
                }
            }
        }

    /**
     * Run [TdApi.OptimizeStorage] when the on-disk media cache approaches the cap, or
     * (lower priority) once per [OPTIMIZE_INTERVAL_MS] for housekeeping. The 24h timer
     * alone proved insufficient — a heavy listening session can pile gigabytes between
     * sweeps if the user doesn't cycle the app — so we now ALSO trigger on a fast probe
     * showing the cache approaching its cap, regardless of when the last sweep ran.
     *
     * Decision matrix (probe → sweep):
     *   - usage ≥ [OPTIMIZE_TRIGGER_BYTES]  → sweep immediately, ignoring timer
     *   - usage < trigger AND 24h elapsed   → sweep (housekeeping)
     *   - otherwise                         → skip
     *
     * Called from:
     *   1. [TdApi.AuthorizationStateReady] — cold start after login.
     *   2. [TdLifecycleBridge.goOnline] — every background → foreground transition.
     *      The fast-probe path makes this cheap (~10 ms metadata read); only when usage
     *      is over the threshold do we pay the file-table walk (50-300 ms on a populated
     *      cache).
     *
     * Runs in the background; the caller does not await. We stamp the timestamp *before*
     * the call returns so a long sweep can't be retriggered by a concurrent invocation.
     */
    fun maybeOptimizeStorage() {
        scope.launch {
            runCatching {
                // [TdApi.GetStorageStatisticsFast] is a metadata-only read (sub-10 ms);
                // [TdApi.OptimizeStorage] walks the file table on a populated ~500 MB
                // cache (50-300 ms). Levin's recommended pattern in
                // tdlib/td#667#issuecomment-521611484: *"you can from time to time use
                // getStorageStatisticsFast to quickly get size of TDLib's cache and run
                // the method optimizeStorage if needed."* The probe is cheap enough to
                // run on every foreground transition.
                val fast = send(TdApi.GetStorageStatisticsFast())
                val usageBytes = fast.filesSize
                val now = System.currentTimeMillis()
                val last = settings.lastStorageOptimizeAt()
                val overThreshold = usageBytes >= OPTIMIZE_TRIGGER_BYTES
                val timerDue = (now - last) >= OPTIMIZE_INTERVAL_MS
                if (!overThreshold && !timerDue) {
                    Log.i(
                        TAG,
                        "OptimizeStorage skipped: cache=${usageBytes / (1024L * 1024L)}MB " +
                            "(under ${OPTIMIZE_TRIGGER_BYTES / (1024L * 1024L)}MB trigger and within 24h)",
                    )
                    return@runCatching
                }
                settings.setLastStorageOptimizeAt(now)
                Log.i(
                    TAG,
                    "OptimizeStorage running: cache=${usageBytes / (1024L * 1024L)}MB " +
                        "(overThreshold=$overThreshold, timerDue=$timerDue)",
                )
                // For OptimizeStorage's eviction-driving limits (size, ttl, count,
                // immunityDelay) TDLib treats 0 as a literal "limit 0" and -1 as
                // "use the default limit". An earlier version passed `count=0`
                // and `immunityDelay=60`, which under "strictest-limit-wins"
                // semantics overrode our intended `size=500MB` cap and made the
                // daily sweep evict everything not currently in flight. Users
                // saw it as the avatar pyramid + cached photos re-downloading
                // the next day. Fix:
                //   • size          = 500 MB hard cap (kept)
                //   • ttl           = 30 days since last access. NOT -1: TDLib's default
                //                     is 23 HOURS (`storage_max_time_from_last_access`), and
                //                     it is applied before the size cap — yesterday's photos
                //                     were deleted daily even from a 20 MB cache
                //   • count         = effectively unlimited. -1 would mean 40 000 files, not
                //                     "no cap"; size drives eviction
                //   • immunityDelay = -1 (TDLib default 1 h — keeps a freshly
                //                     downloaded file safe from eviction during
                //                     the immediate post-download window when
                //                     the user is most likely still looking at
                //                     it; size cap drives long-term eviction)
                // chatLimit stays 0 — per the field's javadoc it "Affects only
                // returned statistics" (number of chats with their own breakdown
                // in the response), not eviction. We don't read those stats, so
                // 0 is the correct "no per-chat breakdown" value.
                //
                // [fileTypes] explicitly scopes eviction to the heavyweight media
                // types. TDLib's null-default ALREADY excludes thumbnails, profile
                // photos, stickers and wallpapers (per TdApi.OptimizeStorage javadoc:
                // *"By default, all types except thumbnails, profile photos, stickers
                // and wallpapers are deleted"*) — so listing this set explicitly is a
                // documentation win, not a behaviour change. Two reasons to keep the
                // explicit form anyway:
                //   • Reading this call site, you can see at a glance what's
                //     touched without having to remember TDLib's default policy.
                //   • Stable across TDLib version bumps. If a future TDLib release
                //     adds a new "secondary" type to the default-exclude set
                //     (e.g. ringtones, notification sounds), our explicit list
                //     stays the same — the new type rides out alongside stickers,
                //     which is the conservative default we'd choose anyway.
                // Levin's tdlib/td#2376 reminder *"don't forget to specify all
                // existing file_types"* applies if you SCOPE differently from us
                // — e.g. evicting only one type. Our list already enumerates
                // every media type we serve.
                send(
                    TdApi.OptimizeStorage(
                        /* size */ 500L * 1024 * 1024,
                        /* ttl  */ STORAGE_TTL_SECONDS,
                        /* count */ Int.MAX_VALUE,
                        /* immunityDelay */ -1,
                        /* fileTypes */ MEDIA_FILE_TYPES,
                        /* chatIds */ null,
                        /* excludeChatIds */ null,
                        /* returnDeletedFileStatistics */ false,
                        /* chatLimit */ 0,
                    ),
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                Log.w(TAG, "OptimizeStorage failed", err)
            }
        }
    }

    class TdException(val code: Int, message: String) : RuntimeException("[$code] $message")

    companion object {
        // TDLib log levels: 0 = fatal, 1 = error, 2 = warning, 5 = verbose. Debug builds
        // surface "error" level (1) for traceability while developing; release stays at
        // fatal-only because TDLib's WebPagesManager spams blockquote / link-preview
        // parses at "error" level which would clutter production crashlog tooling.
        private val LOG_VERBOSITY = if (BuildConfig.DEBUG) 1 else 0
        private const val TAG = "TdClient"

        /** TDLib's downloads, under `filesDir`; also named in `res/xml/file_paths.xml`. */
        private const val FILES_DIR = "tdlib-files"

        private const val ME_ATTEMPTS = 5
        private const val ME_RETRY_DELAY_MS = 2_000L

        // Defense-in-depth ceiling for a single [send] call. Generous enough that
        // legitimately slow TDLib operations (cold-cache GetMessageThreadHistory,
        // SearchMessages against large corpora) complete with headroom. Past 60s
        // the daemon is the problem, not the call — fail the coroutine instead of
        // leaking it. See [send]'s KDoc for the full rationale.
        private const val SEND_TIMEOUT_MS = 60_000L

        /**
         * [TdException.code] for a [send] that hit [SEND_TIMEOUT_MS]. 0 maps to
         * `TdErrorKind.Network` in `TdErrorMapping` — from the user's side a hung call is
         * indistinguishable from a dead connection.
         */
        const val SEND_TIMEOUT_CODE = 0

        /**
         * Requests that must not wait on the global FLOOD_WAIT gate:
         *  - documented offline methods ("this is an offline method"), answered from
         *    TDLib's local state without a server round-trip;
         *  - file transfer control ([TdApi.DownloadFile], [TdApi.CancelDownloadFile]) and
         *    [TdApi.GetStorageStatisticsFast] / [TdApi.OptimizeStorage] / the network
         *    statistics: they only queue or inspect local work, and
         *    TDLib paces the transfers itself on the file DCs. Gating them froze every new
         *    download, the cancel button and the stall watchdog for the whole length of an
         *    account-level FLOOD_WAIT (up to minutes) earned by an unrelated history call;
         *  - client-state control that must never queue behind a flood wait: [TdApi.LogOut],
         *    [TdApi.SetTdlibParameters], [TdApi.SetOption], [TdApi.SetNetworkType],
         *    [TdApi.OpenChat] / [TdApi.CloseChat] (local presence bookkeeping), and the proxy
         *    calls. Gating them made "Sign out" and proxy switching silently hang for the
         *    whole wait — and a proxy switch is often exactly what clears the network
         *    condition. None of them is a content RPC that counts toward the flood bucket.
         *    [TdApi.GetMessage] is deliberately NOT here: it can fall through to the server.
         *    [TdApi.GetMessageLink] IS here: td_api.tl documents it as "an offline method", and
         *    gating it made Share / Copy link / Open in Telegram hang for the whole wait.
         *    [TdApi.GetInternalLinkType] likewise: td_api.tl says it "Can be called before
         *    authorization", and TDLib answers it by parsing the link locally (LinkManager),
         *    with no server round-trip — gating it made every link tap wait out the sanction.
         *    [TdApi.GetMe] too: TDLib keeps the signed-in user in its own store, and bookmarks
         *    and Premium features have no owner until it answers.
         */
        internal fun isOfflineRequest(query: TdApi.Function<*>): Boolean = when (query) {
            is TdApi.GetChat,
            is TdApi.GetUser,
            is TdApi.GetMe,
            is TdApi.GetSupergroup,
            is TdApi.GetBasicGroup,
            is TdApi.GetMessageLocally,
            is TdApi.GetMessageLink,
            is TdApi.GetInternalLinkType,
            is TdApi.GetFile,
            is TdApi.GetRemoteFile,
            is TdApi.GetOption,
            is TdApi.DownloadFile,
            is TdApi.CancelDownloadFile,
            is TdApi.GetStorageStatisticsFast,
            is TdApi.LogOut,
            is TdApi.SetTdlibParameters,
            is TdApi.SetOption,
            is TdApi.SetNetworkType,
            is TdApi.OpenChat,
            is TdApi.CloseChat,
            is TdApi.GetProxies,
            is TdApi.AddProxy,
            is TdApi.EnableProxy,
            is TdApi.DisableProxy,
            is TdApi.RemoveProxy,
            is TdApi.PingProxy,
            is TdApi.TestProxy,
            is TdApi.OptimizeStorage,
            is TdApi.GetNetworkStatistics,
            is TdApi.ResetNetworkStatistics,
            is TdApi.GetStickerOutlineSvgPath,
            is TdApi.GetMessageProperties,
            -> true
            else -> false
        }

        private const val OPTIMIZE_INTERVAL_MS = 24L * 60 * 60 * 1000 // once per day

        /** Media not opened for this long leaves the cache in the daily sweep, whatever its size. */
        private const val STORAGE_TTL_SECONDS = 30 * 24 * 60 * 60

        // Skip OptimizeStorage's file-table walk when usage is below this threshold.
        // Picked at 80% of the cap (500 MB × 0.8 = 400 MB) — far enough below the
        // hard limit that an "in-progress" sweep can still complete naturally before
        // the next day-boundary sweep, but high enough that a typical light user
        // never triggers a walk at all.
        private const val OPTIMIZE_TRIGGER_BYTES = 400L * 1024 * 1024

        // Media file types that participate in our daily storage sweep. Matches
        // what Telegram-Android scopes its automatic eviction to — small types
        // (stickers, profile photos, wallpapers, thumbnails) ride out across
        // sessions because they re-download annoyingly for very little space win.
        // See [TdApi.FileType] subclasses for the full taxonomy.
        private val MEDIA_FILE_TYPES: Array<TdApi.FileType> = arrayOf(
            TdApi.FileTypePhoto(),
            TdApi.FileTypeVideo(),
            TdApi.FileTypeAnimation(),
            TdApi.FileTypeVoiceNote(),
            TdApi.FileTypeAudio(),
            TdApi.FileTypeDocument(),
            TdApi.FileTypeVideoNote(),
        )
        private const val DEFAULT_CODE_LENGTH = 5

        /**
         * [TdException.code] for a networked [send] / [sendBuilt] that was still waiting on
         * the FLOOD_WAIT gate when its native client closed (logout, or TDLib closing the
         * instance) — see [clientGeneration]. Negative, so it collides with no TDLib error
         * code and with [SEND_TIMEOUT_CODE].
         */
        const val CLIENT_CLOSED_CODE = -1

        // Telegram's per-method rate-limit error codes. TDLib reports two distinct
        // codes depending on which protocol layer answered: 420 (legacy MTProto,
        // "FLOOD_WAIT_42") and 429 (newer translation, "Too Many Requests:
        // retry after 42"). Both observed in the field — treat as equivalent.
        // The definition lives in [FloodGate.isFloodWaitCode].
        fun isFloodWaitCode(code: Int): Boolean = FloodGate.isFloodWaitCode(code)

        /**
         * Public helper for callers (e.g. ReportRepository.mapError) that need
         * to surface a "Telegram попросив почекати N секунд" hint from a TDLib
         * error. Returns null when the error is not a flood-wait one, or when
         * the message doesn't carry a parseable second count.
         */
        fun parseFloodWaitSeconds(error: TdApi.Error): Int? {
            if (!isFloodWaitCode(error.code)) return null
            val msg = error.message ?: return null
            return floodWaitSecondsAsInt(msg)
        }

        /** Same as [parseFloodWaitSeconds] but for a [TdException] surfaced from [send]. */
        fun parseFloodWaitSeconds(exception: TdException): Int? {
            if (!isFloodWaitCode(exception.code)) return null
            val msg = exception.message ?: return null
            return floodWaitSecondsAsInt(msg)
        }

        private fun floodWaitSecondsAsInt(message: String): Int? =
            FloodGate.parseSeconds(message)?.takeIf { it <= Int.MAX_VALUE }?.toInt()

        fun create(context: Context, settings: SettingsStore): TdClient {
            check(BuildConfig.TELEGRAM_API_ID != 0 && BuildConfig.TELEGRAM_API_HASH.isNotEmpty()) {
                "Telegram api credentials missing. Add telegram.apiId / telegram.apiHash to local.properties."
            }
            return TdClient(
                context.applicationContext,
                BuildConfig.TELEGRAM_API_ID,
                BuildConfig.TELEGRAM_API_HASH,
                settings,
            )
        }
    }
}

/**
 * Digit count expected by [this] code channel, or null when the channel does not deliver
 * a numeric code (SmsWord, SmsPhrase, FlashCall — those expect a word/phrase or pattern).
 *
 * Why this matters: hardcoding `length = 5` in the OTP UI breaks for the 6-digit
 * TelegramMessage / Fragment codes Telegram has rolled out — and those two are exactly the
 * channels a third-party app actually receives (tdlib/td#2310). Reading [length] from the
 * real [TdApi.AuthenticationCodeType] is the only way to stay correct as Telegram changes
 * channel lengths server-side.
 */
private fun TdApi.AuthenticationCodeType.numericLength(): Int? = when (this) {
    is TdApi.AuthenticationCodeTypeTelegramMessage -> length
    is TdApi.AuthenticationCodeTypeSms -> length
    is TdApi.AuthenticationCodeTypeCall -> length
    is TdApi.AuthenticationCodeTypeMissedCall -> length
    is TdApi.AuthenticationCodeTypeFragment -> length
    is TdApi.AuthenticationCodeTypeFirebaseAndroid -> length
    is TdApi.AuthenticationCodeTypeFirebaseIos -> length
    else -> null
}

private fun TdApi.AuthenticationCodeType.isNumeric(): Boolean = numericLength() != null

/**
 * Pre-render a Ukrainian description of the code-delivery channel so the UI doesn't have
 * to switch on TDLib's [TdApi.AuthenticationCodeType] sum type. [phone] is the active
 * phone number used to enrich SMS / missed-call labels with the destination number.
 *
 * Note on third-party limits: per Aliaksei Levin (tdlib/td#2310) a third-party app's
 * `authenticationCodeInfo.type`/`next_type` can be ONLY TelegramMessage, Fragment, or
 * null — "Only official Telegram mobile apps can authorize using an SMS now." So in
 * practice Hortay only ever sees TelegramMessage (and rarely Fragment for anonymous
 * numbers). The SMS / Call / MissedCall / FlashCall / Firebase branches are dead for us
 * today; they're kept as a defensive total mapping in case Telegram lifts the restriction,
 * NOT because they fire — don't surface "we'll text you" copy on their basis.
 */
private fun TdApi.AuthenticationCodeType.toLabel(res: StringResolver, phone: String): String = when (this) {
    is TdApi.AuthenticationCodeTypeTelegramMessage -> res.getString(R.string.auth_channel_telegram_message)
    is TdApi.AuthenticationCodeTypeSms ->
        if (phone.isNotEmpty()) res.getString(R.string.auth_channel_sms_with_phone, phone)
        else res.getString(R.string.auth_channel_sms)
    is TdApi.AuthenticationCodeTypeSmsWord -> res.getString(R.string.auth_channel_sms_word)
    is TdApi.AuthenticationCodeTypeSmsPhrase -> res.getString(R.string.auth_channel_sms_phrase)
    is TdApi.AuthenticationCodeTypeCall ->
        if (phone.isNotEmpty()) res.getString(R.string.auth_channel_call_with_phone, phone)
        else res.getString(R.string.auth_channel_call)
    is TdApi.AuthenticationCodeTypeMissedCall -> res.getString(R.string.auth_channel_missed_call)
    is TdApi.AuthenticationCodeTypeFlashCall -> res.getString(R.string.auth_channel_flash_call)
    is TdApi.AuthenticationCodeTypeFragment -> res.getString(R.string.auth_channel_fragment)
    is TdApi.AuthenticationCodeTypeFirebaseAndroid,
    is TdApi.AuthenticationCodeTypeFirebaseIos -> res.getString(R.string.auth_channel_firebase)
    else -> res.getString(R.string.auth_channel_other)
}

/**
 * [StringResolver] over the application context that reads [Context.getResources] on every
 * lookup instead of capturing one [android.content.res.Resources]: after an in-app language
 * pick on API 26-32 the application answers with re-localised resources
 * ([dev.lyo.hortay.HortayApp.onAppLanguageChanged]), and a captured object would keep the old
 * language for the rest of the process.
 */
internal class ApplicationStringResolver(private val context: Context) : StringResolver {
    override fun getString(id: Int): String = context.resources.getString(id)

    override fun getString(id: Int, vararg args: Any?): String = context.resources.getString(id, *args)

    override fun getQuantityString(id: Int, count: Int, vararg args: Any?): String =
        context.resources.getQuantityString(id, count, *args)
}
