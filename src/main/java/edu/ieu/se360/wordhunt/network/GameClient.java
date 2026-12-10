package edu.ieu.se360.wordhunt.network;

import edu.ieu.se360.wordhunt.config.ConfigManager;
import edu.ieu.se360.wordhunt.model.PlayerScore;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;


/**
 * TCP Socket client used by the Swing GUI to communicate with {@link GameServer}.
 * Spawns a dedicated background {@code Listener Thread} to read incoming messages
 * asynchronously and dispatch parsed events to registered {@link ServerMessageListener}s.
 */
public class GameClient {
    private String host;
    private int port;
    private String username;

    private Socket socket;
    private BufferedReader in;
    private PrintWriter out;
    private Thread listenerThread;
    private volatile boolean connected;

    private final List<ServerMessageListener> listeners = new CopyOnWriteArrayList<>();

    public GameClient() {
        this(ConfigManager.getInstance().getServerHost(), ConfigManager.getInstance().getTcpPort());
    }

    public GameClient(String host, int port) {
        this.host = (host == null || host.isBlank()) ? "localhost" : host.trim();
        this.port = port > 0 ? port : GameServer.DEFAULT_TCP_PORT;
    }

    public GameClient(String host, int port, ServerMessageListener listener) {
        this(host, port);
        if (listener != null) {
            this.listeners.add(listener);
        }
    }

    /**
     * Connects to the TCP {@link GameServer} and starts the background listener thread.
     */
    public synchronized void connect() throws IOException {
        if (connected) {
            return;
        }
        final Socket localSocket;
        final BufferedReader localIn;
        final PrintWriter localOut;
        try {
            localSocket = new Socket(host, port);
            localIn = new BufferedReader(new InputStreamReader(localSocket.getInputStream(), StandardCharsets.UTF_8));
            localOut = new PrintWriter(new OutputStreamWriter(localSocket.getOutputStream(), StandardCharsets.UTF_8), true);
            socket = localSocket;
            in = localIn;
            out = localOut;
            connected = true;
        } catch (IOException e) {
            connected = false;
            closeSocketResources();
            throw e;
        }

        listenerThread = new Thread(() -> listenLoop(localSocket, localIn, localOut), "WordHunt-ClientListener");
        listenerThread.setDaemon(true);
        listenerThread.start();
    }

    /**
     * Connects to the server and immediately sends {@code JOIN_LOBBY|username}.
     */
    public synchronized void connect(String username) throws IOException {
        this.username = username != null ? username.trim() : "";
        connect();
        if (!this.username.isEmpty()) {
            joinLobby(this.username);
        }
    }

    private void listenLoop(Socket localSocket, BufferedReader localIn, PrintWriter localOut) {
        try {
            String line;
            while (connected && this.socket == localSocket && (line = localIn.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    dispatchServerMessage(trimmed);
                }
            }
            boolean shouldNotify = false;
            synchronized (this) {
                if (connected && this.socket == localSocket) {
                    connected = false;
                    shouldNotify = true;
                }
            }
            if (shouldNotify) {
                notifyConnectionClosed("Server closed the connection.");
            }
        } catch (IOException e) {
            boolean shouldNotify = false;
            synchronized (this) {
                if (connected && this.socket == localSocket) {
                    connected = false;
                    shouldNotify = true;
                }
            }
            if (shouldNotify) {
                notifyConnectionClosed("Connection lost: " + e.getMessage());
            }
        } finally {
            closeLocalResources(localSocket, localIn, localOut);
        }
    }

    private void closeLocalResources(Socket targetSocket, BufferedReader targetIn, PrintWriter targetOut) {
        try {
            if (targetIn != null) {
                targetIn.close();
            }
        } catch (IOException ignored) {
        }
        if (targetOut != null) {
            targetOut.close();
        }
        try {
            if (targetSocket != null && !targetSocket.isClosed()) {
                targetSocket.close();
            }
        } catch (IOException ignored) {
        }
    }

    private synchronized void closeSocketResources() {
        closeLocalResources(socket, in, out);
    }



    /**
     * Parses a raw message from the server and notifies all registered {@link ServerMessageListener}s.
     */
    private void dispatchServerMessage(String rawLine) {
        for (ServerMessageListener listener : listeners) {
            try {
                listener.onRawMessage(rawLine);
            } catch (Exception e) {
                System.err.println("[GameClient] Error in listener onRawMessage: " + e.getMessage());
            }
        }

        String[] parts = Protocol.splitMessage(rawLine);
        if (parts.length == 0) {
            return;
        }
        String type = parts[0].trim().toUpperCase(Locale.ENGLISH);

        switch (type) {
            case Protocol.MSG_LOBBY_USERS -> {
                String csv = parts.length > 1 ? parts[1] : "";
                List<String> users = Protocol.parseCommaSeparatedList(csv);
                for (ServerMessageListener l : listeners) {
                    try { l.onLobbyUsersUpdated(users); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_CHAT_MSG -> {
                String sender = parts.length > 1 ? parts[1] : "";
                String msg = parts.length > 2 ? parts[2] : "";
                for (ServerMessageListener l : listeners) {
                    try { l.onChatMessage(sender, msg); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_MATCH_STARTED -> {
                String lettersCsv = parts.length > 1 ? parts[1] : "";
                int duration = parts.length > 2 ? Protocol.parseIntSafe(parts[2], GameServer.DEFAULT_MATCH_DURATION_SECONDS) : GameServer.DEFAULT_MATCH_DURATION_SECONDS;
                List<Character> boardLetters = Protocol.parseBoardLetters(lettersCsv);
                for (ServerMessageListener l : listeners) {
                    try { l.onMatchStarted(boardLetters, duration); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_TIMER_TICK -> {
                int myRemaining = parts.length > 1 ? Protocol.parseIntSafe(parts[1], 0) : 0;
                int maxMatchRemaining = parts.length > 2 ? Protocol.parseIntSafe(parts[2], myRemaining) : myRemaining;
                for (ServerMessageListener l : listeners) {
                    try { l.onTimerTick(myRemaining); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                    try { l.onPlayerTimerTick(myRemaining, maxMatchRemaining); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_WORD_LOCKED -> {
                String user = parts.length > 1 ? parts[1] : "";
                String word = parts.length > 2 ? parts[2] : "";
                int points = parts.length > 3 ? Protocol.parseIntSafe(parts[3], 0) : 0;
                for (ServerMessageListener l : listeners) {
                    try { l.onWordLocked(user, word, points); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_WORD_REJECTED -> {
                String word = parts.length > 1 ? parts[1] : "";
                String reason = parts.length > 2 ? parts[2] : "Rejected";
                for (ServerMessageListener l : listeners) {
                    try { l.onWordRejected(word, reason); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_SCOREBOARD_UPDATE -> {
                String payload = parts.length > 1 ? parts[1] : "";
                List<PlayerScore> leaderboard = Protocol.parseScoreboard(payload);
                for (ServerMessageListener l : listeners) {
                    try { l.onScoreboardUpdate(leaderboard); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_MATCH_ENDED -> {
                String winner = parts.length > 1 ? parts[1] : "None";
                int winnerScore = parts.length > 2 ? Protocol.parseIntSafe(parts[2], 0) : 0;
                String missedCsv = parts.length > 3 ? parts[3] : "";
                List<String> missedWords = Protocol.parseCommaSeparatedList(missedCsv);
                for (ServerMessageListener l : listeners) {
                    try { l.onMatchEnded(winner, winnerScore, missedWords); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_2X_ACTIVATED -> {
                String user = parts.length > 1 ? parts[1] : "";
                boolean success = parts.length > 2 && Boolean.parseBoolean(parts[2].trim());
                for (ServerMessageListener l : listeners) {
                    try { l.onDoubleScoreActivated(user, success); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_EXTRA_TIME_ACTIVATED -> {
                String user = parts.length > 1 ? parts[1] : "";
                int addedSeconds = parts.length > 2 ? Protocol.parseIntSafe(parts[2], 30) : 30;
                int newRemainingSeconds = parts.length > 3 ? Protocol.parseIntSafe(parts[3], 0) : 0;
                for (ServerMessageListener l : listeners) {
                    try { l.onExtraTimeActivated(user, addedSeconds, newRemainingSeconds); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_FREE_LETTER_GRANTED -> {
                String user = parts.length > 1 ? parts[1] : "";
                char letter = (parts.length > 2 && !parts[2].isBlank()) ? Character.toUpperCase(parts[2].trim().charAt(0)) : '\0';
                for (ServerMessageListener l : listeners) {
                    try { l.onFreeLetterGranted(user, letter); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_TRADE_OFFER_RECEIVED -> {
                String offerId = parts.length > 1 ? parts[1] : "";
                String buyer = parts.length > 2 ? parts[2] : "";
                char letter = (parts.length > 3 && !parts[3].isBlank()) ? Character.toUpperCase(parts[3].trim().charAt(0)) : '\0';
                int points = parts.length > 4 ? Protocol.parseIntSafe(parts[4], 0) : 0;
                int timeoutSeconds = parts.length > 5 ? Protocol.parseIntSafe(parts[5], 15) : 15;
                for (ServerMessageListener l : listeners) {
                    try { l.onTradeOfferReceived(offerId, buyer, letter, points, timeoutSeconds); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_TRADE_COMPLETED -> {
                String offerId = parts.length > 1 ? parts[1] : "";
                String buyer = parts.length > 2 ? parts[2] : "";
                String seller = parts.length > 3 ? parts[3] : "";
                char letter = (parts.length > 4 && !parts[4].isBlank()) ? Character.toUpperCase(parts[4].trim().charAt(0)) : '\0';
                int points = parts.length > 5 ? Protocol.parseIntSafe(parts[5], 0) : 0;
                for (ServerMessageListener l : listeners) {
                    try { l.onTradeCompleted(offerId, buyer, seller, letter, points); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_TRADE_EXPIRED -> {
                String offerId = parts.length > 1 ? parts[1] : "";
                String buyer = parts.length > 2 ? parts[2] : "";
                char letter = (parts.length > 3 && !parts[3].isBlank()) ? Character.toUpperCase(parts[3].trim().charAt(0)) : '\0';
                String reason = parts.length > 4 ? parts[4] : "Offer expired";
                for (ServerMessageListener l : listeners) {
                    try { l.onTradeExpired(offerId, buyer, letter, reason); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_TRADE_REJECTED -> {
                String reason = parts.length > 1 ? parts[1] : "Trade rejected";
                for (ServerMessageListener l : listeners) {
                    try { l.onTradeRejected(reason); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            case Protocol.MSG_ERROR -> {
                String reason = parts.length > 1 ? parts[1] : "Server error";
                for (ServerMessageListener l : listeners) {
                    try { l.onServerError(reason); } catch (Exception e) { System.err.println("[GameClient] Listener error: " + e.getMessage()); }
                }
            }
            default -> {
                // Unrecognized or custom message already delivered via onRawMessage
            }
        }
    }

    private void notifyConnectionClosed(String reason) {
        for (ServerMessageListener l : listeners) {
            try {
                l.onConnectionClosed(reason);
            } catch (Exception ignored) {
            }
        }
    }

    // =========================================================================
    // High-Level Client Actions
    // =========================================================================

    public void joinLobby(String username) {
        this.username = username != null ? username.trim() : "";
        sendRawMessage(Protocol.buildJoinLobby(this.username));
    }

    public void sendChatMessage(String username, String message) {
        sendRawMessage(Protocol.buildChat(username, message));
    }

    public void sendChatMessage(String message) {
        sendChatMessage(this.username, message);
    }

    public void startMatch(String username) {
        sendRawMessage(Protocol.buildStartMatch(username));
    }

    public void startMatch() {
        startMatch(this.username);
    }

    public void submitWord(String username, String word) {
        sendRawMessage(Protocol.buildSubmitWord(username, word));
    }

    public void submitWord(String word) {
        submitWord(this.username, word);
    }

    public void activateDoubleScore(String username) {
        sendRawMessage(Protocol.buildActivate2x(username));
    }

    public void activateDoubleScore() {
        activateDoubleScore(this.username);
    }

    public void activateExtraTime(String username) {
        sendRawMessage(Protocol.buildActivateExtraTime(username));
    }

    public void activateExtraTime() {
        activateExtraTime(this.username);
    }

    public void useFreeLetter(String username) {
        sendRawMessage(Protocol.buildUseFreeLetter(username));
    }

    public void useFreeLetter() {
        useFreeLetter(this.username);
    }

    public void sendTradeOffer(String username, char letter, int points) {
        sendRawMessage(Protocol.buildTradeOffer(username, letter, points));
    }

    public void sendTradeOffer(char letter, int points) {
        sendTradeOffer(this.username, letter, points);
    }

    public void acceptTradeOffer(String username, String offerId) {
        sendRawMessage(Protocol.buildTradeAccept(username, offerId));
    }

    public void acceptTradeOffer(String offerId) {
        acceptTradeOffer(this.username, offerId);
    }

    public void ignoreTradeOffer(String username, String offerId) {
        sendRawMessage(Protocol.buildTradeIgnore(username, offerId));
    }

    public void ignoreTradeOffer(String offerId) {
        ignoreTradeOffer(this.username, offerId);
    }

    public void leaveMatch(String username) {
        sendRawMessage(Protocol.buildLeaveMatch(username));
    }

    public void leaveMatch() {
        leaveMatch(this.username);
    }

    public void leaveLobby(String username) {
        sendRawMessage(Protocol.buildLeave(username));
    }

    public void leaveLobby() {
        leaveLobby(this.username);
    }

    /**
     * Sends a raw protocol line to the server.
     */
    public synchronized void sendRawMessage(String rawLine) {
        if (connected && out != null && rawLine != null) {
            out.println(rawLine);
        }
    }

    /**
     * Sends {@code LEAVE} if a username is set and closes the socket connection cleanly.
     */
    public synchronized void disconnect() {
        if (!connected) {
            return;
        }
        try {
            if (username != null && !username.isBlank() && out != null) {
                out.println(Protocol.buildLeave(username));
            }
        } catch (Exception ignored) {
        }
        connected = false;
        try {
            if (in != null) {
                in.close();
            }
        } catch (IOException ignored) {
        }
        if (out != null) {
            out.close();
        }
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }

    public void addMessageListener(ServerMessageListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void setMessageListener(ServerMessageListener listener) {
        listeners.clear();
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeMessageListener(ServerMessageListener listener) {
        listeners.remove(listener);
    }

    public boolean isConnected() {
        return connected && socket != null && !socket.isClosed();
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = (host == null || host.isBlank()) ? "localhost" : host.trim();
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port > 0 ? port : GameServer.DEFAULT_TCP_PORT;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }
}
