package edu.ieu.se360.wordhunt.network;

import edu.ieu.se360.wordhunt.model.PlayerScore;

import java.util.List;

/**
 * Listener interface for receiving real-time server events from {@link GameClient}'s
 * background listener thread.
 * All callback methods have default no-op implementations so GUI views can either
 * override specific callbacks or handle raw messages via {@link #onRawMessage(String)}.
 */
public interface ServerMessageListener {

    /**
     * Invoked for every raw line received from the server before or alongside parsed callbacks.
     */
    default void onRawMessage(String rawMessage) {
    }

    /**
     * Invoked when {@code LOBBY_USERS|user1,user2} is received.
     */
    default void onLobbyUsersUpdated(List<String> usernames) {
    }

    /**
     * Invoked when {@code CHAT_MSG|username|message} is received.
     */
    default void onChatMessage(String username, String message) {
    }

    /**
     * Invoked when {@code MATCH_STARTED|K,A,L,E,M...|90} is received.
     */
    default void onMatchStarted(List<Character> boardLetters, int durationSeconds) {
    }

    /**
     * Invoked every second when {@code TIMER_TICK|remainingSeconds} (or {@code TIMER_TICK|myRemaining|maxMatchRemaining}) is received.
     */
    default void onTimerTick(int remainingSeconds) {
    }

    /**
     * Invoked every second when {@code TIMER_TICK|myRemainingSeconds|maxMatchRemainingSeconds} is received,
     * providing both the player's personal remaining time and the maximum remaining time across all active players.
     */
    default void onPlayerTimerTick(int myRemainingSeconds, int maxMatchRemainingSeconds) {
    }

    /**
     * Invoked when {@code WORD_LOCKED|username|word|pointsEarned} is received.
     */
    default void onWordLocked(String username, String word, int pointsEarned) {
    }

    /**
     * Invoked when {@code WORD_REJECTED|word|reason} is received.
     */
    default void onWordRejected(String word, String reason) {
    }

    /**
     * Invoked when {@code SCOREBOARD_UPDATE|user1:score1:words1,user2:score2:words2} is received.
     */
    default void onScoreboardUpdate(List<PlayerScore> leaderboard) {
    }

    /**
     * Invoked when {@code MATCH_ENDED|winnerUsername|winnerScore|missedWord1,missedWord2,missedWord3} is received.
     */
    default void onMatchEnded(String winnerUsername, int winnerScore, List<String> missedWords) {
    }

    /**
     * Invoked when {@code 2X_ACTIVATED|username|success} is received.
     */
    default void onDoubleScoreActivated(String username, boolean success) {
    }

    /**
     * Invoked when {@code EXTRA_TIME_ACTIVATED|username|addedSeconds|newRemainingSeconds} is received.
     */
    default void onExtraTimeActivated(String username, int addedSeconds, int newRemainingSeconds) {
    }

    /**
     * Invoked when {@code FREE_LETTER_GRANTED|username|letter} is received.
     */
    default void onFreeLetterGranted(String username, char letter) {
    }

    /**
     * Invoked when {@code TRADE_OFFER_RECEIVED|offerId|buyer|letter|points|timeoutSeconds} is received.
     */
    default void onTradeOfferReceived(String offerId, String buyer, char letter, int points, int timeoutSeconds) {
    }

    /**
     * Invoked when {@code TRADE_COMPLETED|offerId|buyer|seller|letter|points} is received.
     */
    default void onTradeCompleted(String offerId, String buyer, String seller, char letter, int points) {
    }

    /**
     * Invoked when {@code TRADE_EXPIRED|offerId|buyer|letter|reason} is received.
     */
    default void onTradeExpired(String offerId, String buyer, char letter, String reason) {
    }

    /**
     * Invoked when {@code TRADE_REJECTED|reason} is received.
     */
    default void onTradeRejected(String reason) {
    }

    /**
     * Invoked when {@code ERROR|reason} is received from the server.
     */
    default void onServerError(String reason) {
    }

    /**
     * Invoked if the connection to the server is lost or closed.
     */
    default void onConnectionClosed(String reason) {
    }
}
