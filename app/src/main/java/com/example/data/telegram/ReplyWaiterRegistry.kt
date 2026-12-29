package com.example.data.telegram

import kotlinx.coroutines.CompletableDeferred

/**
 * Thread-safe waiter registry that eliminates the SendMessage/reply race condition and ensures
 * only replies strictly newer than the sent message ID can satisfy the active command.
 *
 * Flow:
 * 1. registerWaiter(chatId) BEFORE calling SendMessage.
 * 2. Any replies arriving while SendMessage is still in flight are buffered (never lost).
 * 3. onCommandSent(waiter, sentMessageId) confirms the exact sent ID, drops any stale buffered
 *    replies (<= sentMessageId), and completes immediately if a newer reply is already buffered.
 * 4. Subsequent replies arriving via onIncomingReply() complete the waiter immediately if and only
 *    if reply.messageId > waiter.minMessageId.
 */
class ReplyWaiterRegistry {

    class PendingWaiter(
        val chatId: Long,
        @Volatile var minMessageId: Long,
        @Volatile var isSendConfirmed: Boolean = false,
        val deferred: CompletableDeferred<BotReply> = CompletableDeferred()
    )

    private val lock = Any()
    private var activeWaiter: PendingWaiter? = null
    private val lastMessageIdByChat = mutableMapOf<Long, Long>()
    private val bufferedReplies = mutableListOf<BotReply>()

    fun registerWaiter(chatId: Long): PendingWaiter {
        synchronized(lock) {
            activeWaiter?.deferred?.cancel()
            val baseline = lastMessageIdByChat[chatId] ?: 0L
            val waiter = PendingWaiter(
                chatId = chatId,
                minMessageId = baseline,
                isSendConfirmed = false
            )
            activeWaiter = waiter
            bufferedReplies.clear()
            return waiter
        }
    }

    /**
     * Confirms the outgoing message ID returned by SendMessage (or UpdateMessageSendSucceeded).
     * Drops any buffered replies older than or equal to sentMessageId, and immediately completes
     * the waiter if a newer reply already arrived before SendMessage returned.
     */
    fun onCommandSent(waiter: PendingWaiter, sentMessageId: Long) {
        synchronized(lock) {
            if (sentMessageId > (lastMessageIdByChat[waiter.chatId] ?: 0L)) {
                lastMessageIdByChat[waiter.chatId] = sentMessageId
            }
            if (activeWaiter !== waiter || waiter.deferred.isCompleted) return

            waiter.isSendConfirmed = true
            if (sentMessageId > waiter.minMessageId) {
                waiter.minMessageId = sentMessageId
            }

            bufferedReplies.removeAll { it.chatId == waiter.chatId && it.messageId <= waiter.minMessageId }

            val matching = bufferedReplies
                .filter { it.chatId == waiter.chatId && it.messageId > waiter.minMessageId }
                .minByOrNull { it.messageId }

            if (matching != null) {
                bufferedReplies.clear()
                activeWaiter = null
                waiter.deferred.complete(matching)
            }
        }
    }

    /**
     * Records a confirmed outgoing message ID so future waiters never accept older replies.
     */
    fun recordSentMessageId(chatId: Long, messageId: Long) {
        if (messageId <= 0L) return
        synchronized(lock) {
            val prev = lastMessageIdByChat[chatId] ?: 0L
            if (messageId > prev) {
                lastMessageIdByChat[chatId] = messageId
            }
        }
    }

    /**
     * Called directly from TDLib's UpdateNewMessage callback.
     * Returns true if this reply immediately completed an active waiter.
     */
    fun onIncomingReply(reply: BotReply): Boolean {
        synchronized(lock) {
            val prev = lastMessageIdByChat[reply.chatId] ?: 0L
            if (reply.messageId > prev) {
                lastMessageIdByChat[reply.chatId] = reply.messageId
            }

            val waiter = activeWaiter ?: return false
            if (waiter.chatId != reply.chatId || waiter.deferred.isCompleted) return false

            if (!waiter.isSendConfirmed) {
                // Buffer replies arriving while SendMessage is still in flight; validate against
                // the real sentMessageId the instant onCommandSent() runs.
                if (reply.messageId > waiter.minMessageId) {
                    bufferedReplies.add(reply)
                }
                return false
            }

            return if (reply.messageId > waiter.minMessageId) {
                activeWaiter = null
                bufferedReplies.clear()
                waiter.deferred.complete(reply)
                true
            } else {
                // Late reply from a previous command: ignore for the active waiter.
                false
            }
        }
    }

    fun removeWaiter(waiter: PendingWaiter) {
        synchronized(lock) {
            if (activeWaiter === waiter) {
                activeWaiter = null
                bufferedReplies.clear()
            }
        }
    }

    fun cancelActiveWaiter() {
        synchronized(lock) {
            activeWaiter?.deferred?.cancel()
            activeWaiter = null
            bufferedReplies.clear()
        }
    }
}
