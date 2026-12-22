package io.github.firstagentdev.byezapret

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * WS-R Android owner (L2 steps 5-6): store + controller construction and the release
 * invariant (contract 7, ADR-0001:644): ranking data is created and read ONLY in debug
 * builds — release renders the plain catalog order exactly as today, with no entry
 * point and no badges. The run never outlives its owner controller (kill = terminal
 * without commit).
 */
internal object WsRankingWiring {

    fun store(context: Context): RankingSnapshotStore = RankingSnapshotStore(
        persistence = SharedPrefsWsRankingPersistence(
            context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE),
        ),
        logDir = File(context.filesDir, "ws-r"),
    )

    /** Contract 7: outside DEBUG the ranking input is always null (catalog fallback). */
    fun rankingSnapshot(context: Context): RankingSnapshot? =
        if (BuildConfig.DEBUG) store(context).load() else null

    /** Fresh single-flight controller for one owner; every state arrives on the main thread. */
    fun newController(context: Context, onState: (RankingRunState) -> Unit): RankingRunController {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        return RankingRunController(
            executor = Executors.newSingleThreadExecutor(),
            callbackExecutor = Executor { Handler(Looper.getMainLooper()).post(it) },
            store = store(appContext),
            runTask = { WsRankingRun.run(UserStrategyListStore(SharedPrefsUserStrategyListPersistence(prefs)).load()) },
            clock = { System.currentTimeMillis() },
            onState = onState,
        )
    }
}
