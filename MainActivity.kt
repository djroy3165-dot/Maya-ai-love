package com.jarvisai.bengali

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.jarvisai.bengali.data.*
import com.jarvisai.bengali.ui.JarvisRootScreen
import com.jarvisai.bengali.voice.BengaliVoiceManager
import com.jarvisai.bengali.voice.DetectedAndroidVoice
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var store: LocalStore
    private lateinit var apiClient: ApiClient
    private lateinit var voiceManager: BengaliVoiceManager

    private val settingsState = mutableStateOf(VoiceSettings())
    private val messagesState = mutableStateOf<List<ChatMessage>>(emptyList())
    private val remindersState = mutableStateOf<List<ReminderItem>>(emptyList())
    private val appsState = mutableStateOf<List<SupportedApp>>(emptyList())
    private val deviceVoicesState = mutableStateOf<List<DetectedAndroidVoice>>(emptyList())
    private val isThinkingState = mutableStateOf(false)
    private val isSpeakingState = mutableStateOf(false)
    private val isListeningState = mutableStateOf(false)
    private val noticeState = mutableStateOf<String?>(null)

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startVoiceInput()
            } else {
                noticeState.value = "সোনা, মাইক্রোফোন অনুমতি না দিলে আমি তোমার কথা শুনতে পারবো না।"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        store = LocalStore(this)
        settingsState.value = store.loadVoiceSettings()
        messagesState.value = store.loadMessages()
        remindersState.value = store.loadReminders()

        val openingGreeting = BengaliGreetingProvider.currentGreeting()
        if (messagesState.value.isEmpty()) {
            val greetMsg = ChatMessage(
                role = "assistant",
                text = openingGreeting.message,
                isGreeting = true
            )
            messagesState.value = listOf(greetMsg)
            store.saveMessages(messagesState.value)
        }

        apiClient = ApiClient { settingsState.value.serverBaseUrl }
        voiceManager = BengaliVoiceManager(
            context = this,
            apiClient = apiClient,
            scope = lifecycleScope,
            onSpeakingChange = { isSpeakingState.value = it },
            onListeningChange = { isListeningState.value = it },
            onVoicesUpdated = { deviceVoicesState.value = it },
            onNotice = { noticeState.value = it }
        )

        lifecycleScope.launch {
            appsState.value = apiClient.fetchSupportedApps()
        }

        setContent {
            JarvisRootScreen(
                greeting = openingGreeting,
                messages = messagesState.value,
                reminders = remindersState.value,
                apps = appsState.value,
                settings = settingsState.value,
                deviceVoices = deviceVoicesState.value,
                isThinking = isThinkingState.value,
                isSpeaking = isSpeakingState.value,
                isListening = isListeningState.value,
                notice = noticeState.value,
                onDismissNotice = { noticeState.value = null },
                onSendMessage = { sendMessage(it) },
                onToggleMic = { handleMicTap() },
                onSpeakText = { voiceManager.speak(it, settingsState.value, forceSpeak = true) },
                onStopSpeaking = { voiceManager.stopSpeaking() },
                onPreviewVoice = { voiceManager.previewVoice(settingsState.value) },
                onUpdateSettings = { updated ->
                    settingsState.value = updated
                    store.saveVoiceSettings(updated)
                },
                onRefreshVoices = { voiceManager.refreshVoices() },
                onApproveAction = { approveAction(it) },
                onDeclineAction = { declineAction(it) },
                onAddReminder = { title, iso ->
                    val next = listOf(ReminderItem(title = title, datetimeIso = iso)) + remindersState.value
                    remindersState.value = next
                    store.saveReminders(next)
                    noticeState.value = "সোনা, \"$title\" রিমাইন্ডারটি যোগ করা হয়েছে।"
                },
                onToggleReminder = { id ->
                    val next = remindersState.value.map {
                        if (it.id == id) it.copy(completed = !it.completed) else it
                    }
                    remindersState.value = next
                    store.saveReminders(next)
                },
                onClearHistory = {
                    messagesState.value = emptyList()
                    store.saveMessages(emptyList())
                },
                onRequestOpenApp = { app ->
                    val action = PendingAction(
                        id = java.util.UUID.randomUUID().toString(),
                        type = "open_app_or_website",
                        label = "${app.bengaliName} খুলুন",
                        description = "${app.bengaliName} (${app.webUrl}) খুলতে অনুমতি দাও সোনা।",
                        url = app.webUrl
                    )
                    val msg = ChatMessage(
                        role = "assistant",
                        text = "সোনা, তুমি কি ${app.bengaliName} খুলতে চাও? নিচে অনুমতি দাও।",
                        pendingActions = listOf(action)
                    )
                    messagesState.value = messagesState.value + msg
                    store.saveMessages(messagesState.value)
                }
            )
        }
    }

    private fun handleMicTap() {
        if (isSpeakingState.value) {
            voiceManager.stopSpeaking()
        }
        if (isListeningState.value) {
            voiceManager.stopListening()
            return
        }
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            startVoiceInput()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startVoiceInput() {
        voiceManager.startListening { transcript ->
            sendMessage(transcript)
        }
    }

    private fun sendMessage(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || isThinkingState.value) return

        voiceManager.stopSpeaking()
        val userMsg = ChatMessage(role = "user", text = clean)
        val historyBefore = messagesState.value
        messagesState.value = historyBefore + userMsg
        store.saveMessages(messagesState.value)
        isThinkingState.value = true

        lifecycleScope.launch {
            val result = apiClient.sendChat(clean, historyBefore, remindersState.value)
            isThinkingState.value = false
            result.onSuccess { res ->
                val replyMsg = ChatMessage(
                    role = "assistant",
                    text = res.reply,
                    pendingActions = res.pendingActions
                )
                messagesState.value = messagesState.value + replyMsg
                store.saveMessages(messagesState.value)
                voiceManager.speak(res.reply, settingsState.value, forceSpeak = false)
            }.onFailure { err ->
                val errMsg = ChatMessage(
                    role = "assistant",
                    text = err.message ?: "সোনা, সার্ভারের সাথে সংযোগে সমস্যা হয়েছে।",
                    isError = true
                )
                messagesState.value = messagesState.value + errMsg
                store.saveMessages(messagesState.value)
            }
        }
    }

    private fun approveAction(action: PendingAction) {
        updateActionStatus(action.id, "approved")
        when (action.type) {
            "open_app_or_website" -> {
                val url = action.url.orEmpty()
                if (url.startsWith("https://") || url.startsWith("http://")) {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }.onFailure {
                        noticeState.value = "সোনা, এই লিংকটি খোলার জন্য উপযুক্ত অ্যাপ পাওয়া যায়নি।"
                    }
                } else {
                    noticeState.value = "নিরাপত্তা যাচাই ব্যর্থ হয়েছে—লিংকটি নিরাপদ নয়।"
                }
            }
            "create_reminder" -> {
                val title = action.title.orEmpty()
                val dt = action.datetimeIso.orEmpty()
                if (title.isNotBlank() && dt.isNotBlank()) {
                    val next = listOf(ReminderItem(title = title, datetimeIso = dt)) + remindersState.value
                    remindersState.value = next
                    store.saveReminders(next)
                    noticeState.value = "সোনা, \"$title\" রিমাইন্ডারটি সেভ করা হয়েছে।"
                }
            }
            "delete_reminder" -> {
                val id = action.reminderId.orEmpty()
                val next = remindersState.value.filterNot { it.id == id }
                remindersState.value = next
                store.saveReminders(next)
                noticeState.value = "সোনা, রিমাইন্ডারটি মুছে ফেলা হয়েছে।"
            }
        }
    }

    private fun declineAction(action: PendingAction) {
        updateActionStatus(action.id, "declined")
        noticeState.value = "ঠিক আছে সোনা, তোমার অনুমতি ছাড়া কাজটি করা হয়নি।"
    }

    private fun updateActionStatus(actionId: String, status: String) {
        messagesState.value = messagesState.value.map { msg ->
            if (msg.pendingActions.none { it.id == actionId }) msg
            else msg.copy(
                pendingActions = msg.pendingActions.map { a ->
                    if (a.id == actionId) a.copy(status = status) else a
                }
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        voiceManager.release()
    }
}
