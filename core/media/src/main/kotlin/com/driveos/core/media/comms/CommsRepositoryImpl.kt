package com.driveos.core.media.comms

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import com.driveos.core.media.NotificationAccessChecker
import com.driveos.core.media.R
import com.driveos.core.media.listener.NotificationListenerBridge
import com.driveos.core.model.ApplicationScope
import com.driveos.core.model.CallResult
import com.driveos.core.model.CallState
import com.driveos.core.model.CommsAccess
import com.driveos.core.model.CommsRepository
import com.driveos.core.model.Dispatcher
import com.driveos.core.model.DriveClock
import com.driveos.core.model.DriveDispatchers
import com.driveos.core.model.DrivingStateRepository
import com.driveos.core.model.FavoriteContact
import com.driveos.core.model.MessageNotification
import com.driveos.core.model.NotificationPriorityFilter
import com.driveos.core.model.ProfileRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [CommsRepository] combining:
 * - Active profile's favorites + optional starred system contacts (`READ_CONTACTS`).
 * - Distraction-safe messaging notifications from [NotificationListenerBridge] via [MessageExtractor]
 *   and [NotificationPriorityFilter] (in-memory only, ranked with favorites visible while driving).
 * - Call state from [TelephonyManager] (when available and permitted) merged with ongoing call notifications via
 *   [CallStateResolver].
 * - `ACTION_CALL` when `CALL_PHONE` is granted, falling back to `ACTION_DIAL` (A-028, COMPLIANCE §5).
 */
@Singleton
class CommsRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileRepository: ProfileRepository,
    private val accessChecker: NotificationAccessChecker,
    private val bridge: NotificationListenerBridge,
    private val priorityFilter: NotificationPriorityFilter,
    private val drivingStateRepository: DrivingStateRepository,
    private val clock: DriveClock,
    @ApplicationScope private val appScope: CoroutineScope,
    @Dispatcher(DriveDispatchers.IO) private val ioDispatcher: CoroutineDispatcher,
    @Dispatcher(DriveDispatchers.MAIN) private val mainDispatcher: CoroutineDispatcher,
) : CommsRepository {

    private val telephonyManager: TelephonyManager? = context.getSystemService()
    private val rawFactory = RawNotificationFactory(context)
    private val extractor = MessageExtractor(
        ownPackage = context.packageName,
        sensitivePlaceholder = context.getString(R.string.driveos_message_sensitive_hidden),
    )

    private val _access = MutableStateFlow(snapshotAccess())
    override val access: StateFlow<CommsAccess> = _access.asStateFlow()

    init {
        appScope.launch {
            bridge.connected.collect { refreshAccess() }
        }
    }

    private val rawNotifications: StateFlow<List<RawNotification>> = bridge.notifications
        .map { sbns -> rawFactory.fromAll(sbns) }
        .stateIn(appScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    private val starredContacts: Flow<List<FavoriteContact>> = access
        .map { it.contactsGranted }
        .distinctUntilChanged()
        .flatMapLatest { granted ->
            if (!granted) {
                flowOf(emptyList())
            } else {
                flow { emit(queryStarredContacts()) }.catch { emit(emptyList()) }
            }
        }

    override val favorites: Flow<List<FavoriteContact>> = combine(
        profileRepository.activeProfile.map { it.favoriteContacts }.distinctUntilChanged(),
        starredContacts,
    ) { profileFavs, starred ->
        FavoriteContacts.merge(profileFavs, starred)
    }.distinctUntilChanged()

    override val messages: StateFlow<List<MessageNotification>> = combine(
        rawNotifications.map { raws -> extractor.extractAll(raws) }.distinctUntilChanged(),
        favorites.map { list -> list.map { it.name }.toSet() }.onStart { emit(emptySet()) },
        drivingStateRepository.drivingState,
        priorityFilter.policy,
    ) { extracted, favoriteNames, drivingState, _ ->
        priorityFilter.rank(extracted, favoriteNames, drivingState)
            .filterNot { it.suppressed }
            .map { it.notification }
    }
        .distinctUntilChanged()
        .stateIn(appScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    private val telephonyState: Flow<TelephonySample?> = access
        .map { it.phoneStateGranted }
        .distinctUntilChanged()
        .flatMapLatest { granted ->
            val tm = telephonyManager
            val hasTelephony = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
            if (tm == null || !hasTelephony || !granted) {
                flowOf(null)
            } else {
                observeTelephony(tm)
            }
        }
        .catch { emit(null) }

    override val callState: StateFlow<CallState> = combine(
        telephonyState,
        bridge.connected,
        rawNotifications.map { CallStateResolver.fromNotifications(it) }.distinctUntilChanged(),
    ) { telephony, connected, notifCall ->
        val hasTelephony = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        val reason = if (!hasTelephony) {
            context.getString(R.string.driveos_call_state_no_telephony)
        } else {
            context.getString(R.string.driveos_call_state_unavailable)
        }
        CallStateResolver.resolve(
            telephony = telephony,
            listenerConnected = connected,
            notificationCall = notifCall,
            unavailableReason = reason,
        )
    }
        .catch { emit(CallState.Unavailable(context.getString(R.string.driveos_call_state_unavailable))) }
        .distinctUntilChanged()
        .stateIn(
            appScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            CallState.Unavailable(context.getString(R.string.driveos_call_state_unavailable)),
        )

    @SuppressLint("MissingPermission")
    override suspend fun call(contact: FavoriteContact): CallResult = withContext(mainDispatcher) {
        val number = contact.phoneNumber.trim()
        if (number.isEmpty()) return@withContext CallResult.FAILED
        val telUri = Uri.fromParts("tel", number, null)
        val canDirectCall = hasPermission(Manifest.permission.CALL_PHONE)
        val action = if (canDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val resolved = runCatching {
            context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()
        if (resolved == null) {
            // If ACTION_CALL had no handler, try ACTION_DIAL before giving up.
            if (canDirectCall) {
                val dialIntent = Intent(Intent.ACTION_DIAL, telUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val dialResolved = runCatching {
                    context.packageManager.resolveActivity(dialIntent, PackageManager.MATCH_DEFAULT_ONLY)
                }.getOrNull()
                if (dialResolved != null) {
                    return@withContext runCatching {
                        context.startActivity(dialIntent)
                        CallResult.DIALER_OPENED
                    }.getOrElse { CallResult.FAILED }
                }
            }
            return@withContext CallResult.NO_TELEPHONY
        }
        runCatching {
            context.startActivity(intent)
            if (canDirectCall) CallResult.STARTED else CallResult.DIALER_OPENED
        }.getOrElse { e ->
            if (e is SecurityException) CallResult.PERMISSION_REQUIRED else CallResult.FAILED
        }
    }

    override suspend fun addFavorite(contact: FavoriteContact) = withContext(ioDispatcher) {
        val current = profileRepository.activeProfile.value
        val updated = FavoriteContacts.upsert(current.favoriteContacts, contact)
        profileRepository.update(
            current.copy(
                favoriteContacts = updated,
                updatedAtEpochMs = clock.nowEpochMs(),
            ),
        )
    }

    override suspend fun removeFavorite(contactId: String) = withContext(ioDispatcher) {
        if (contactId.startsWith(FavoriteContacts.STARRED_ID_PREFIX)) return@withContext
        val current = profileRepository.activeProfile.value
        val updated = FavoriteContacts.remove(current.favoriteContacts, contactId)
        if (updated != current.favoriteContacts) {
            profileRepository.update(
                current.copy(
                    favoriteContacts = updated,
                    updatedAtEpochMs = clock.nowEpochMs(),
                ),
            )
        }
    }

    override suspend fun dismiss(key: String) {
        bridge.cancelNotification(key)
    }

    override suspend fun reply(key: String, text: String): Boolean = withContext(mainDispatcher) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return@withContext false
        val sbn = bridge.find(key) ?: return@withContext false
        val notification = sbn.notification ?: return@withContext false
        val action = ReplyActions.find(notification) ?: return@withContext false
        ReplyActions.send(context, action, trimmed)
    }

    override fun refreshAccess() {
        _access.value = snapshotAccess()
    }

    private fun snapshotAccess(): CommsAccess = CommsAccess(
        contactsGranted = hasPermission(Manifest.permission.READ_CONTACTS),
        callPhoneGranted = hasPermission(Manifest.permission.CALL_PHONE),
        phoneStateGranted = hasPermission(Manifest.permission.READ_PHONE_STATE),
        notificationAccessGranted = accessChecker.isGranted(),
    )

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun queryStarredContacts(): List<FavoriteContact> = withContext(ioDispatcher) {
        val out = ArrayList<FavoriteContact>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.STARRED} = 1"
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
                while (cursor.moveToNext() && out.size < MAX_STARRED) {
                    val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                    if (number.isEmpty()) continue
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else number
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().ifBlank { number } else number
                    val photo = if (photoIdx >= 0) cursor.getString(photoIdx) else null
                    out += FavoriteContact(
                        id = "${FavoriteContacts.STARRED_ID_PREFIX}$id",
                        name = name,
                        phoneNumber = number,
                        photoUri = photo,
                    )
                }
            }
        }
        out
    }

    @SuppressLint("MissingPermission")
    private fun observeTelephony(tm: TelephonyManager): Flow<TelephonySample?> = callbackFlow {
        var lastStatus: TelephonyCallStatus? = null
        var since = clock.nowEpochMs()
        fun emitState(rawState: Int) {
            val mapped = when (rawState) {
                TelephonyManager.CALL_STATE_RINGING -> TelephonyCallStatus.RINGING
                TelephonyManager.CALL_STATE_OFFHOOK -> TelephonyCallStatus.OFFHOOK
                else -> TelephonyCallStatus.IDLE
            }
            if (mapped != lastStatus) {
                lastStatus = mapped
                since = clock.nowEpochMs()
            }
            trySend(TelephonySample(mapped, since))
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = emitState(state)
            }
            try {
                tm.registerTelephonyCallback(context.mainExecutor, cb)
            } catch (e: SecurityException) {
                trySend(null)
                close()
                return@callbackFlow
            }
            awaitClose { runCatching { tm.unregisterTelephonyCallback(cb) } }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) = emitState(state)
            }
            try {
                @Suppress("DEPRECATION")
                tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            } catch (e: SecurityException) {
                trySend(null)
                close()
                return@callbackFlow
            }
            awaitClose {
                @Suppress("DEPRECATION")
                runCatching { tm.listen(listener, PhoneStateListener.LISTEN_NONE) }
            }
        }
    }.distinctUntilChanged()

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val MAX_STARRED = 24
    }
}
