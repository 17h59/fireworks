package app.fwchat.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.fwchat.FwChatApp
import app.fwchat.MainActivity
import app.fwchat.R
import app.fwchat.domain.ChatEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/**
 * Service de premier plan (type dataSync) qui protège le processus pendant une génération: sans lui,
 * Android gèle l'app dès qu'elle passe en arrière-plan et la connexion au flux est coupée.
 *
 * Aucune logique métier: il affiche une notification discrète et s'arrête de lui-même quand le moteur n'a
 * plus de génération en cours. Il est démarré par [app.fwchat.AppContainer]. Il fonctionne même si la
 * permission POST_NOTIFICATIONS est refusée (la notification est alors invisible, le processus reste protégé).
 */
class GenerationService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Doit être appelé immédiatement après startForegroundService().
        try {
            ensureChannel()
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: Exception) {
            // Premier plan refusé par le système: on s'arrête sans planter.
            stopSelf()
            return START_NOT_STICKY
        }
        holdCpu()
        // Un seul observateur, même si le service reçoit plusieurs commandes de démarrage.
        watcher?.cancel()
        watcher = scope.launch {
            val engine = (application as FwChatApp).container.engine
            awaitIdle(engine.busy())
            // false = un nouveau démarrage attend déjà: il garde le service (et le premier plan).
            if (stopSelfResult(startId)) ServiceCompat.stopForeground(this@GenerationService, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        // Si le processus est tué, la génération est perdue de toute façon: pas de redémarrage automatique.
        return START_NOT_STICKY
    }

    /** Android 15: le type dataSync a un budget de temps. À l'expiration, on s'arrête proprement. */
    @RequiresApi(35)
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForegroundAndSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    /** Écran éteint, le premier plan seul ne garantit pas que le processeur reste éveillé pour lire le flux. */
    private fun holdCpu() {
        try {
            val lock = wakeLock ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fwchat:generation")
                .apply { setReferenceCounted(false) }.also { wakeLock = it }
            lock.acquire(WAKE_LOCK_MAX_MS)
        } catch (e: Exception) {
            // Un confort: la génération continue sans.
        }
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.generation_channel_name), NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.generation_channel_description)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_generation)
            .setContentTitle(getString(R.string.generation_notification_title))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private companion object {
        const val CHANNEL_ID = "generation"
        const val NOTIFICATION_ID = 1
        const val WAKE_LOCK_MAX_MS = 60L * 60 * 1000
    }
}

/** Une réponse, un compactage ou une question à part est en cours. */
internal fun ChatEngine.busy(): Flow<Boolean> =
    combine(generatingChats, asidesRunning) { chats, asides -> chats.isNotEmpty() || asides > 0 }.distinctUntilChanged()

/**
 * Suspend jusqu'à un vrai repos. Le délai couvre les enchaînements (une fin suivie aussitôt d'un début): en arrière-plan,
 * Android refuserait de redémarrer un service arrêté trop tôt.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun awaitIdle(busy: Flow<Boolean>, lingerMs: Long = 1_500) {
    busy.transformLatest { if (!it) { delay(lingerMs); emit(Unit) } }.first()
}
