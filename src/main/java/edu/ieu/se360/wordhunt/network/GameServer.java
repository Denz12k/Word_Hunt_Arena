package edu.ieu.se360.wordhunt.network;

import edu.ieu.se360.wordhunt.config.ConfigManager;
import edu.ieu.se360.wordhunt.database.DatabaseManager;
import edu.ieu.se360.wordhunt.database.MatchDAO;
import edu.ieu.se360.wordhunt.database.UserDAO;
import edu.ieu.se360.wordhunt.engine.GameSession;
import edu.ieu.se360.wordhunt.engine.TradeAcceptResult;
import edu.ieu.se360.wordhunt.engine.WordSubmissionResult;
import edu.ieu.se360.wordhunt.model.LetterTradeOffer;
import edu.ieu.se360.wordhunt.model.PlayerScore;
import edu.ieu.se360.wordhunt.rmi.RmiServerManager;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.rmi.RemoteException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Multithreaded TCP Socket Game Server for Word Hunt Arena.
 * <ul>
 *     <li>Listens on a {@link ServerSocket} (default port 5555).</li>
 *     <li>Manages client connections using {@link Executors#newCachedThreadPool()} and {@link ClientHandler}.</li>
 *     <li>Manages the 90-second match countdown timer using a {@link ScheduledExecutorService},
 *         broadcasting {@code TIMER_TICK} every second.</li>
 *     <li>Persists match results via {@link UserDAO} and {@link MatchDAO} when the timer reaches 0
 *         and broadcasts {@code MATCH_ENDED}.</li>
 *     <li>Provides a {@code main} entry point that starts both the RMI Registry/Services and the TCP Socket Server.</li>
 * </ul>
 */
public class GameServer {
    public static final int DEFAULT_TCP_PORT = 5555;
    public static final int DEFAULT_MATCH_DURATION_SECONDS = 120;
    private static final String TIME_UP_MESSAGE = "Your time is up! Waiting for players in Extra Time.";

    private final int tcpPort;
    private final int matchDurationSeconds;
    private final UserDAO userDAO;
    private final MatchDAO matchDAO;
    private final RmiServerManager rmiServerManager;

    private final ExecutorService clientThreadPool;
    private final ScheduledExecutorService timerScheduler;
    private final CopyOnWriteArrayList<ClientHandler> clients;
    private final ConcurrentHashMap<String, ClientHandler> lobbyClientsByUsername;
    private final Set<String> activeMatchPlayers;
    private final ConcurrentHashMap<String, AtomicInteger> playerRemainingSeconds;
    private final ConcurrentHashMap<String, ScheduledFuture<?>> tradeTimeoutTasks;
    private final ConcurrentHashMap<String, Set<String>> tradeEligibleOpponents;

    private ServerSocket serverSocket;
    private volatile boolean running;
    private volatile GameSession activeSession;
    private volatile ScheduledFuture<?> timerTask;
    private final AtomicInteger remainingSeconds;

    public GameServer() {
        this(
                ConfigManager.getInstance().getTcpPort(),
                ConfigManager.getInstance().getMatchDurationSeconds(),
                new UserDAO(),
                new MatchDAO(),
                new RmiServerManager()
        );
    }

    public GameServer(int tcpPort) {
        this(
                tcpPort,
                ConfigManager.getInstance().getMatchDurationSeconds(),
                new UserDAO(),
                new MatchDAO(),
                new RmiServerManager()
        );
    }

    public GameServer(int tcpPort, int matchDurationSeconds, UserDAO userDAO, MatchDAO matchDAO, RmiServerManager rmiServerManager) {
        this.tcpPort = tcpPort > 0 ? tcpPort : DEFAULT_TCP_PORT;
        this.matchDurationSeconds = matchDurationSeconds > 0 ? matchDurationSeconds : DEFAULT_MATCH_DURATION_SECONDS;
        this.userDAO = userDAO != null ? userDAO : new UserDAO();
        this.matchDAO = matchDAO != null ? matchDAO : new MatchDAO();
        this.rmiServerManager = rmiServerManager;

        this.clientThreadPool = Executors.newCachedThreadPool();
        this.timerScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "WordHunt-MatchTimer");
            t.setDaemon(true);
            return t;
        });
        this.clients = new CopyOnWriteArrayList<>();
        this.lobbyClientsByUsername = new ConcurrentHashMap<>();
        this.activeMatchPlayers = ConcurrentHashMap.newKeySet();
        this.playerRemainingSeconds = new ConcurrentHashMap<>();
        this.tradeTimeoutTasks = new ConcurrentHashMap<>();
        this.tradeEligibleOpponents = new ConcurrentHashMap<>();
        this.remainingSeconds = new AtomicInteger(0);

        if (this.rmiServerManager != null) {
            this.rmiServerManager.setSessionSupplier(this::getActiveSession);
            this.rmiServerManager.setHintEligibilityValidator(this::isPlayerEligibleForHint);
        }
    }

    /**
     * Starts the RMI services (if configured) and begins accepting TCP connections in a blocking loop.
     */
    public void start() throws IOException {
        if (running) {
            return;
        }
        DatabaseManager.getInstance().initializeDatabase();

        if (rmiServerManager != null && !rmiServerManager.isRunning()) {
            try {
                rmiServerManager.start();
                rmiServerManager.setSessionSupplier(this::getActiveSession);
                rmiServerManager.setHintEligibilityValidator(this::isPlayerEligibleForHint);
            } catch (RemoteException e) {
                System.err.println("[GameServer] Warning: Could not start RMI Server: " + e.getMessage());
            }
        }

        serverSocket = new ServerSocket(tcpPort);
        running = true;
        System.out.println("==============================================================");
        System.out.println(" Word Hunt Arena - Server Started");
        String advertisedHost = System.getProperty("java.rmi.server.hostname");
        String lanIp = (advertisedHost != null && !advertisedHost.isBlank()) ? advertisedHost : detectLanIpv4Address();
        System.out.println(" LAN IP (Other PCs): " + lanIp + "  (Same PC: localhost)");
        System.out.println(" TCP Socket Port   : " + tcpPort);
        if (rmiServerManager != null) {
            System.out.println(" RMI Registry Port : " + rmiServerManager.getPort());
        }
        System.out.println(" Match Duration    : " + matchDurationSeconds + " seconds");
        System.out.println(" Waiting for players to connect...");
        System.out.println("==============================================================");

        while (running) {
            try {
                Socket clientSocket = serverSocket.accept();
                System.out.println("[Socket Server] Accepted connection from " + clientSocket.getRemoteSocketAddress());
                ClientHandler handler = new ClientHandler(clientSocket, this);
                clients.add(handler);
                clientThreadPool.execute(handler);
            } catch (SocketException e) {
                if (running) {
                    System.err.println("[Socket Server] Socket error while accepting client: " + e.getMessage());
                }
                break;
            } catch (IOException e) {
                if (running) {
                    System.err.println("[Socket Server] I/O error accepting client connection: " + e.getMessage());
                }
            }
        }
    }

    /**
     * Starts the TCP server asynchronously on a background thread (useful for tests or embedded launch).
     */
    public void startAsync() {
        Thread serverThread = new Thread(() -> {
            try {
                start();
            } catch (IOException e) {
                if (running) {
                    System.err.println("[GameServer] Server stopped with error: " + e.getMessage());
                }
            }
        }, "WordHunt-AcceptorThread");
        serverThread.setDaemon(true);
        serverThread.start();
    }

    // =========================================================================
    // Protocol Command Handlers
    // =========================================================================

    /**
     * Handles {@code JOIN_LOBBY|username}.
     * Rejects duplicate active sessions for the same username (case-insensitive).
     */
    public synchronized void handleJoinLobby(String username, ClientHandler handler) {
        if (username == null || username.isBlank() || handler == null) {
            return;
        }
        if (handler.getUsername() != null && !handler.getUsername().isBlank()) {
            handler.sendMessage(Protocol.buildError("Already joined lobby on this connection."));
            return;
        }
        String trimmed = username.trim();
        if (trimmed.contains(",") || trimmed.contains(":") || trimmed.contains("|")) {
            handler.sendMessage(Protocol.buildError("Username cannot contain ',', ':' or '|' characters."));
            return;
        }

        // Check for an already active session with the same username (case-insensitive)
        for (Map.Entry<String, ClientHandler> entry : lobbyClientsByUsername.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(trimmed)) {
                ClientHandler existingHandler = entry.getValue();
                if (existingHandler != null && existingHandler != handler && existingHandler.isConnected()) {
                    System.out.println("[Lobby] Rejected duplicate session for username: " + trimmed);
                    handler.sendMessage(Protocol.buildError("Username '" + trimmed + "' is already connected in the lobby."));
                    clients.remove(handler);
                    handler.disconnect();
                    return;
                }
                lobbyClientsByUsername.remove(entry.getKey());
            }
        }

        handler.setUsername(trimmed);
        lobbyClientsByUsername.put(trimmed, handler);
        clients.addIfAbsent(handler);

        System.out.println("[Lobby] Player joined lobby: " + trimmed + " (Total in lobby: " + lobbyClientsByUsername.size() + ")");
        broadcastLobbyUsers();

        // If a match is already active, add the late-joining player to the session and sync state
        GameSession session = this.activeSession;
        if (session != null && session.isActive()) {
            session.addPlayer(trimmed);
            String normalized = normalizeUsername(trimmed);
            activeMatchPlayers.add(normalized);
            int joinRemaining = Math.max(0, remainingSeconds.get());
            AtomicInteger existingTimer = playerRemainingSeconds.putIfAbsent(normalized, new AtomicInteger(joinRemaining));
            int effectiveRemaining = existingTimer != null ? Math.max(0, existingTimer.get()) : joinRemaining;
            if (rmiServerManager != null) {
                rmiServerManager.setActiveGameSession(session);
            }
            handler.sendMessage(Protocol.buildMatchStarted(session.getBoardLetters(), effectiveRemaining));
            broadcastScoreboardUpdate(session);
        }
    }

    /**
     * Handles {@code CHAT|username|message}.
     */
    public void handleChat(String username, String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        String safeUser = (username == null || username.isBlank()) ? "Player" : username.trim();
        System.out.println("[Chat] " + safeUser + ": " + message);
        broadcastToLobby(Protocol.buildChatMsg(safeUser, message));
    }

    /**
     * Handles {@code START_MATCH|username}.
     * Initializes a new {@link GameSession}, notifies RMI Hint service, broadcasts {@code MATCH_STARTED}
     * and initial {@code SCOREBOARD_UPDATE}, and starts the 90-second countdown timer.
     */
    public synchronized void handleStartMatch(String startedByUsername) {
        handleStartMatch(startedByUsername, null);
    }

    public synchronized void handleStartMatch(String startedByUsername, ClientHandler sender) {
        if (activeSession != null && activeSession.isActive()) {
            System.out.println("[Match] Match start requested by " + startedByUsername + ", but a match is already in progress.");
            if (sender != null) {
                sender.sendMessage(Protocol.buildError("A match is already in progress. Please wait until all players finish or leave."));
            }
            return;
        }

        cancelCurrentTimer();
        cancelAllTradeTimeouts();

        GameSession newSession = new GameSession();
        activeMatchPlayers.clear();
        playerRemainingSeconds.clear();
        for (String user : lobbyClientsByUsername.keySet()) {
            newSession.addPlayer(user);
            String normalized = normalizeUsername(user);
            activeMatchPlayers.add(normalized);
            playerRemainingSeconds.put(normalized, new AtomicInteger(matchDurationSeconds));
        }
        if (startedByUsername != null && !startedByUsername.isBlank()) {
            newSession.addPlayer(startedByUsername.trim());
            String normalizedStarter = normalizeUsername(startedByUsername);
            activeMatchPlayers.add(normalizedStarter);
            playerRemainingSeconds.putIfAbsent(normalizedStarter, new AtomicInteger(matchDurationSeconds));
        }

        this.activeSession = newSession;
        if (rmiServerManager != null) {
            rmiServerManager.setActiveGameSession(newSession);
        }

        this.remainingSeconds.set(matchDurationSeconds);

        System.out.println("[Match] Match started by " + startedByUsername
                + " | Board: " + newSession.getBoardLetters()
                + " | Duration: " + matchDurationSeconds + "s");

        broadcastToLobby(Protocol.buildMatchStarted(newSession.getBoardLetters(), matchDurationSeconds));
        broadcastScoreboardUpdate(newSession);

        startCountdownTimer(newSession, matchDurationSeconds);
    }

    /**
     * Starts the 1-second periodic personal timer task using {@link ScheduledExecutorService}.
     * Each active player has an independent countdown (supporting +30s Extra Time).
     * The match ends only when every active player's remaining time reaches 0 (or all players leave).
     */
    private void startCountdownTimer(GameSession session, int durationSeconds) {
        remainingSeconds.set(durationSeconds);
        final ScheduledFuture<?>[] selfRef = new ScheduledFuture<?>[1];
        ScheduledFuture<?> scheduled = timerScheduler.scheduleAtFixedRate(() -> {
            try {
                synchronized (GameServer.this) {
                    if (activeSession != session || !session.isActive()) {
                        if (selfRef[0] != null) {
                            selfRef[0].cancel(false);
                        }
                        if (timerTask == selfRef[0]) {
                            timerTask = null;
                        }
                        return;
                    }
                    if (activeMatchPlayers.isEmpty()) {
                        endMatch();
                        return;
                    }
                    int maxRemaining = 0;
                    List<String> newlyTimedOutPlayers = new ArrayList<>();
                    for (String normalizedUser : activeMatchPlayers) {
                        AtomicInteger timer = playerRemainingSeconds.computeIfAbsent(normalizedUser, k -> new AtomicInteger(0));
                        int current = timer.get();
                        int updated = current > 0 ? timer.decrementAndGet() : 0;
                        if (updated < 0) {
                            timer.set(0);
                            updated = 0;
                        }
                        if (current > 0 && updated <= 0) {
                            newlyTimedOutPlayers.add(normalizedUser);
                        }
                        if (updated > maxRemaining) {
                            maxRemaining = updated;
                        }
                    }
                    remainingSeconds.set(maxRemaining);
                    broadcastPersonalTimerTicks(maxRemaining);
                    if (maxRemaining <= 0) {
                        endMatch();
                    } else if (!newlyTimedOutPlayers.isEmpty()) {
                        for (String timedOutUser : newlyTimedOutPlayers) {
                            cancelBuyerPendingTrades(session, timedOutUser, "Buyer's time expired");
                        }
                        revalidatePendingTrades(session);
                    }
                }
            } catch (Exception e) {
                System.err.println("[Match Timer] Error in timer tick: " + e.getMessage());
            }
        }, 1, 1, TimeUnit.SECONDS);
        selfRef[0] = scheduled;
        timerTask = scheduled;
    }

    /**
     * Handles {@code SUBMIT_WORD|username|word}.
     * Validates the word via {@link GameSession#submitWord(String, String)}.
     * If accepted, broadcasts {@code WORD_LOCKED} and {@code SCOREBOARD_UPDATE}.
     * If rejected, sends {@code WORD_REJECTED} directly to the submitting client.
     */
    public synchronized void handleSubmitWord(String username, String word, ClientHandler sender) {
        GameSession session = this.activeSession;
        if (session == null || !session.isActive()) {
            if (sender != null) {
                sender.sendMessage(Protocol.buildWordRejected(word, "No active match is running."));
            }
            return;
        }
        if (!activeMatchPlayers.contains(normalizeUsername(username))) {
            if (sender != null) {
                sender.sendMessage(Protocol.buildWordRejected(word, "You have already left the active match."));
            }
            return;
        }
        if (isPlayerTimeUp(username)) {
            if (sender != null) {
                sender.sendMessage(Protocol.buildWordRejected(word, TIME_UP_MESSAGE));
            }
            return;
        }

        WordSubmissionResult result = session.submitWord(username, word);
        if (result.isSuccess()) {
            System.out.println("[Match] WORD_LOCKED: " + result.getUsername()
                    + " -> " + result.getWord() + " (+" + result.getPointsAwarded() + " pts)");
            broadcastToMatchPlayers(Protocol.buildWordLocked(result.getUsername(), result.getWord(), result.getPointsAwarded()));
            broadcastScoreboardUpdate(session);
        } else {
            String reason = formatRejectionReason(result);
            System.out.println("[Match] WORD_REJECTED for " + username + " (" + result.getWord() + "): " + reason);
            if (sender != null) {
                sender.sendMessage(Protocol.buildWordRejected(result.getWord(), reason));
            }
        }
    }

    private String formatRejectionReason(WordSubmissionResult result) {
        if (result == null) {
            return "Invalid word";
        }
        if (result.getMessage() != null && !result.getMessage().isBlank()) {
            return result.getMessage();
        }
        return result.getStatus().name();
    }

    /**
     * Handles {@code ACTIVATE_2X|username}.
     */
    public synchronized void handleActivate2x(String username, ClientHandler sender) {
        GameSession session = this.activeSession;
        if (session == null || !session.isActive() || !activeMatchPlayers.contains(normalizeUsername(username))) {
            return;
        }
        if (isPlayerTimeUp(username)) {
            if (sender != null) {
                sender.sendMessage(Protocol.buildError(TIME_UP_MESSAGE));
            }
            return;
        }
        boolean activated = session.activateDoubleScorePowerUp(username);
        System.out.println("[Match] 2x Power-Up requested by " + username + " -> " + (activated ? "ACTIVATED" : "UNAVAILABLE"));
        if (sender != null) {
            sender.sendMessage(Protocol.build2xActivated(username, activated));
        }
    }

    /**
     * Handles {@code ACTIVATE_EXTRA_TIME|username}.
     * Adds personal extra time (+30s by default) to the requesting player's countdown
     * and notifies all active match players.
     */
    public synchronized void handleActivateExtraTime(String username, ClientHandler sender) {
        GameSession session = this.activeSession;
        ClientHandler targetClient = sender != null ? sender : findClientByUsername(username);
        if (session == null || !session.isActive() || !activeMatchPlayers.contains(normalizeUsername(username))) {
            if (targetClient != null) {
                targetClient.sendMessage(Protocol.buildError("No active match is running."));
            }
            return;
        }
        if (isPlayerTimeUp(username)) {
            if (targetClient != null) {
                targetClient.sendMessage(Protocol.buildError(TIME_UP_MESSAGE));
            }
            return;
        }

        boolean activated = session.activateExtraTimePowerUp(username);
        if (!activated) {
            System.out.println("[Match] Extra Time Power-Up rejected for " + username);
            if (targetClient != null) {
                targetClient.sendMessage(Protocol.buildError("Extra Time power-up unavailable (already used or 3/3 power-up limit reached)."));
            }
            return;
        }

        int addedSeconds = session.getExtraTimeSeconds();
        String normalized = normalizeUsername(username);
        AtomicInteger playerTimer = playerRemainingSeconds.computeIfAbsent(normalized, k -> new AtomicInteger(Math.max(0, remainingSeconds.get())));
        int newRemaining = playerTimer.addAndGet(addedSeconds);
        int maxRemaining = computeMaxRemainingSeconds();
        remainingSeconds.set(maxRemaining);

        System.out.println("[Match] Extra Time Power-Up activated by " + username
                + " (+" + addedSeconds + "s -> " + newRemaining + "s | match max: " + maxRemaining + "s)");
        broadcastToMatchPlayers(Protocol.buildExtraTimeActivated(username, addedSeconds, newRemaining));
        broadcastPersonalTimerTicks(maxRemaining);
    }

    /**
     * Handles {@code USE_FREE_LETTER|username}.
     * Grants a random missing letter to the requesting player's personal letter pool.
     */
    public synchronized void handleUseFreeLetter(String username, ClientHandler sender) {
        GameSession session = this.activeSession;
        ClientHandler targetClient = sender != null ? sender : findClientByUsername(username);
        if (session == null || !session.isActive() || !activeMatchPlayers.contains(normalizeUsername(username))) {
            if (targetClient != null) {
                targetClient.sendMessage(Protocol.buildError("No active match is running."));
            }
            return;
        }
        if (isPlayerTimeUp(username)) {
            if (targetClient != null) {
                targetClient.sendMessage(Protocol.buildError(TIME_UP_MESSAGE));
            }
            return;
        }

        Character grantedLetter = session.useFreeLetterPowerUp(username);
        if (grantedLetter == null) {
            System.out.println("[Match] Free Letter Power-Up rejected for " + username);
            if (targetClient != null) {
                targetClient.sendMessage(Protocol.buildError("Free Letter power-up unavailable (already used, 3/3 power-up limit reached, or no missing letters)."));
            }
            return;
        }

        System.out.println("[Match] Free Letter Power-Up granted to " + username + " -> '" + grantedLetter + "'");
        if (targetClient != null) {
            targetClient.sendMessage(Protocol.buildFreeLetterGranted(username, grantedLetter));
        }
    }

    /**
     * Handles {@code TRADE_OFFER|username|letter|points}.
     * Creates a pending trade offer, notifies eligible opponents (active, time > 0, possessing the letter)
     * as well as the buyer, and schedules a 15-second expiration timeout.
     */
    public synchronized void handleTradeOffer(String buyer, char letter, int points, ClientHandler sender) {
        GameSession session = this.activeSession;
        ClientHandler buyerClient = sender != null ? sender : findClientByUsername(buyer);
        if (session == null || !session.isActive() || !activeMatchPlayers.contains(normalizeUsername(buyer))) {
            if (buyerClient != null) {
                buyerClient.sendMessage(Protocol.buildTradeRejected("No active match is running."));
            }
            return;
        }
        if (isPlayerTimeUp(buyer)) {
            if (buyerClient != null) {
                buyerClient.sendMessage(Protocol.buildTradeRejected(TIME_UP_MESSAGE));
            }
            return;
        }
        if (letter == '\0' || !Character.isLetter(letter)) {
            if (buyerClient != null) {
                buyerClient.sendMessage(Protocol.buildTradeRejected("Invalid letter requested for trade."));
            }
            return;
        }

        LetterTradeOffer offer = session.createTradeOffer(buyer, letter, points);
        if (offer == null) {
            String reason = resolveTradeOfferCreationFailureReason(session, buyer, letter, points);
            System.out.println("[Trade] Offer rejected for " + buyer + " ('" + letter + "', " + points + " pts): " + reason);
            if (buyerClient != null) {
                buyerClient.sendMessage(Protocol.buildTradeRejected(reason));
            }
            return;
        }

        // Find all eligible opponents: active in match, connected, not buyer, time > 0, owns at least 1 copy of requested letter
        List<ClientHandler> eligibleHandlers = new ArrayList<>();
        Set<String> eligibleUsernames = new HashSet<>();
        Character requestedLetter = offer.getRequestedLetter();
        for (Map.Entry<String, ClientHandler> entry : lobbyClientsByUsername.entrySet()) {
            String candidateName = entry.getKey();
            ClientHandler candidateHandler = entry.getValue();
            if (candidateHandler == null || !candidateHandler.isConnected()) {
                continue;
            }
            if (!activeMatchPlayers.contains(normalizeUsername(candidateName))) {
                continue;
            }
            if (candidateName.equalsIgnoreCase(offer.getBuyerUsername())) {
                continue;
            }
            if (isPlayerTimeUp(candidateName)) {
                continue;
            }
            if (session.getPlayerBoard(candidateName).contains(requestedLetter)) {
                eligibleHandlers.add(candidateHandler);
                eligibleUsernames.add(candidateName.trim());
            }
        }

        if (eligibleHandlers.isEmpty()) {
            session.expireTradeOffer(offer.getOfferId());
            String reason = "No opponent has that letter available.";
            System.out.println("[Trade] Offer " + offer.getOfferId() + " cancelled immediately: " + reason);
            if (buyerClient != null) {
                buyerClient.sendMessage(Protocol.buildTradeRejected(reason));
            }
            return;
        }

        int timeoutSeconds = session.getTradeOfferTimeoutSeconds();
        String offerMsg = Protocol.buildTradeOfferReceived(
                offer.getOfferId(),
                offer.getBuyerUsername(),
                offer.getRequestedLetter(),
                offer.getOfferedPoints(),
                timeoutSeconds
        );

        tradeEligibleOpponents.put(offer.getOfferId(), eligibleUsernames);

        // Notify all eligible opponents and the buyer
        for (ClientHandler opponent : eligibleHandlers) {
            opponent.sendMessage(offerMsg);
        }
        if (buyerClient != null && buyerClient.isConnected()) {
            buyerClient.sendMessage(offerMsg);
        }

        System.out.println("[Trade] Offer " + offer.getOfferId() + " opened by " + offer.getBuyerUsername()
                + " for '" + offer.getRequestedLetter() + "' (" + offer.getOfferedPoints()
                + " pts, " + eligibleHandlers.size() + " eligible opponent(s), timeout " + timeoutSeconds + "s)");

        // Schedule 15-second expiration timeout (does NOT burn buyer's trade right)
        final String offerId = offer.getOfferId();
        ScheduledFuture<?> timeoutFuture = timerScheduler.schedule(() -> {
            synchronized (GameServer.this) {
                tradeTimeoutTasks.remove(offerId);
                tradeEligibleOpponents.remove(offerId);
                if (activeSession != session || !session.isActive()) {
                    return;
                }
                LetterTradeOffer expired = session.expireTradeOffer(offerId);
                if (expired != null) {
                    String reason = "Offer timed out (" + timeoutSeconds + "s)";
                    System.out.println("[Trade] Offer " + offerId + " expired: " + reason);
                    broadcastToMatchPlayers(Protocol.buildTradeExpired(
                            expired.getOfferId(),
                            expired.getBuyerUsername(),
                            expired.getRequestedLetter(),
                            reason
                    ));
                }
            }
        }, timeoutSeconds, TimeUnit.SECONDS);
        tradeTimeoutTasks.put(offerId, timeoutFuture);
    }

    private String resolveTradeOfferCreationFailureReason(GameSession session, String buyer, char letter, int points) {
        PlayerScore ps = session.getPlayerScore(buyer);
        if (ps != null && ps.isTradeCompleted()) {
            return "You have already completed your 1 allowed letter trade for this match.";
        }
        for (LetterTradeOffer existing : session.getActiveTradeOffers().values()) {
            if (existing.isPending() && buyer.trim().equalsIgnoreCase(existing.getBuyerUsername())) {
                return "You already have a pending trade offer. Wait for it to finish.";
            }
        }
        if (points < session.getMinTradeOfferPoints() || points > session.getMaxTradeOfferPoints()) {
            return "Offered points must be between " + session.getMinTradeOfferPoints()
                    + " and " + session.getMaxTradeOfferPoints() + ".";
        }
        char upper = Character.toUpperCase(letter);
        if (!session.getBoardLetters().contains(upper)) {
            return "Requested letter '" + upper + "' is not on the starting board.";
        }
        return "Unable to create trade offer.";
    }

    /**
     * Handles {@code TRADE_ACCEPT|username|offerId}.
     * First eligible seller to accept wins atomically; broadcasts {@code TRADE_COMPLETED} and {@code SCOREBOARD_UPDATE}.
     */
    public synchronized void handleTradeAccept(String seller, String offerId, ClientHandler sender) {
        GameSession session = this.activeSession;
        ClientHandler sellerClient = sender != null ? sender : findClientByUsername(seller);
        if (session == null || !session.isActive() || !activeMatchPlayers.contains(normalizeUsername(seller))) {
            if (sellerClient != null) {
                sellerClient.sendMessage(Protocol.buildTradeRejected("No active match is running."));
            }
            return;
        }
        if (isPlayerTimeUp(seller)) {
            if (sellerClient != null) {
                sellerClient.sendMessage(Protocol.buildTradeRejected(TIME_UP_MESSAGE));
            }
            return;
        }

        LetterTradeOffer pendingOffer = session.getActiveTradeOffer(offerId);
        if (pendingOffer != null && pendingOffer.isPending()) {
            String buyer = pendingOffer.getBuyerUsername();
            if (!activeMatchPlayers.contains(normalizeUsername(buyer)) || isPlayerTimeUp(buyer)) {
                LetterTradeOffer expired = session.expireTradeOffer(pendingOffer.getOfferId());
                if (expired != null) {
                    cancelTradeTimeout(expired.getOfferId());
                    tradeEligibleOpponents.remove(expired.getOfferId());
                    broadcastToMatchPlayers(Protocol.buildTradeExpired(
                            expired.getOfferId(),
                            expired.getBuyerUsername(),
                            expired.getRequestedLetter(),
                            "Buyer is no longer eligible"
                    ));
                }
                if (sellerClient != null) {
                    sellerClient.sendMessage(Protocol.buildTradeRejected("Buyer is no longer active or their time is up."));
                }
                return;
            }
        }

        TradeAcceptResult result = session.acceptTradeOffer(offerId, seller);
        if (result.isSuccess()) {
            String resolvedOfferId = result.getOffer() != null ? result.getOffer().getOfferId() : offerId;
            cancelTradeTimeout(resolvedOfferId);
            tradeEligibleOpponents.remove(resolvedOfferId);

            System.out.println("[Trade] Completed " + resolvedOfferId + ": " + result.getSellerUsername()
                    + " -> " + result.getBuyerUsername() + " ('" + result.getLetter() + "' for +" + result.getPointsAwarded() + " pts)");
            broadcastToMatchPlayers(Protocol.buildTradeCompleted(
                    resolvedOfferId,
                    result.getBuyerUsername(),
                    result.getSellerUsername(),
                    result.getLetter(),
                    result.getPointsAwarded()
            ));
            broadcastScoreboardUpdate(session);
        } else {
            String reason = (result.getMessage() != null && !result.getMessage().isBlank())
                    ? result.getMessage()
                    : "Trade offer could not be accepted.";
            System.out.println("[Trade] Accept rejected for " + seller + " on " + offerId + ": " + reason);
            if (sellerClient != null) {
                sellerClient.sendMessage(Protocol.buildTradeRejected(reason));
            }
        }
    }

    /**
     * Handles {@code TRADE_IGNORE|username|offerId}.
     * Records the opponent's decline; if all eligible opponents have declined, expires the offer immediately
     * without consuming the buyer's trade right.
     */
    public synchronized void handleTradeIgnore(String seller, String offerId) {
        GameSession session = this.activeSession;
        if (session == null || !session.isActive() || !activeMatchPlayers.contains(normalizeUsername(seller))) {
            return;
        }
        LetterTradeOffer offer = session.getActiveTradeOffer(offerId);
        if (offer == null || !offer.isPending()) {
            return;
        }

        boolean recorded = session.ignoreTradeOffer(offerId, seller);
        if (!recorded) {
            return;
        }

        String resolvedOfferId = offer.getOfferId();
        if (!offer.isExpired()) {
            Set<String> eligible = tradeEligibleOpponents.get(resolvedOfferId);
            if (eligible != null) {
                boolean anyRemainingEligible = false;
                for (String opp : eligible) {
                    if (!activeMatchPlayers.contains(normalizeUsername(opp)) || isPlayerTimeUp(opp)) {
                        continue;
                    }
                    ClientHandler oppClient = findClientByUsername(opp);
                    if (oppClient == null || !oppClient.isConnected()) {
                        continue;
                    }
                    if (!offer.isIgnoredBy(opp)) {
                        anyRemainingEligible = true;
                        break;
                    }
                }
                if (!anyRemainingEligible) {
                    session.expireTradeOffer(resolvedOfferId);
                }
            }
        }

        if (offer.isExpired()) {
            cancelTradeTimeout(resolvedOfferId);
            tradeEligibleOpponents.remove(resolvedOfferId);
            String reason = "All opponents declined";
            System.out.println("[Trade] Offer " + resolvedOfferId + " expired early: " + reason);
            broadcastToMatchPlayers(Protocol.buildTradeExpired(
                    resolvedOfferId,
                    offer.getBuyerUsername(),
                    offer.getRequestedLetter(),
                    reason
            ));
        }
    }

    /**
     * Handles {@code LEAVE|username}.
     */
    /**
     * Handles {@code LEAVE_MATCH|username}.
     * Removes the player from the active match roster while keeping them connected in the lobby.
     * If all players in the match have left, terminates the match and stops the countdown timer.
     */
    public synchronized void handleLeaveMatch(String username) {
        removePlayerFromActiveMatch(username, "left the match");
    }

    private synchronized void removePlayerFromActiveMatch(String username, String reason) {
        GameSession session = this.activeSession;
        if (session == null || !session.isActive() || username == null || username.isBlank()) {
            return;
        }
        String normalized = normalizeUsername(username);
        playerRemainingSeconds.remove(normalized);
        if (activeMatchPlayers.remove(normalized)) {
            System.out.println("[Match] Player '" + username.trim() + "' " + reason
                    + " (Remaining active players: " + activeMatchPlayers.size() + ")");
            if (activeMatchPlayers.isEmpty()) {
                session.setActive(false);
                cancelCurrentTimer();
                cancelAllTradeTimeouts();
                playerRemainingSeconds.clear();
                this.activeSession = null;
                this.remainingSeconds.set(0);
                if (rmiServerManager != null) {
                    rmiServerManager.setActiveGameSession(null);
                }
                System.out.println("[Match] All players left the match. Match terminated and countdown timer stopped.");
            } else {
                cancelBuyerPendingTrades(session, username, "Buyer " + reason);
                revalidatePendingTrades(session);
                int maxRemaining = computeMaxRemainingSeconds();
                remainingSeconds.set(maxRemaining);
                if (maxRemaining <= 0) {
                    endMatch();
                } else {
                    broadcastPersonalTimerTicks(maxRemaining);
                }
            }
        }
    }

    /**
     * Cancels and expires all pending trade offers created by the specified buyer
     * (e.g., when the buyer leaves the match, disconnects, or their personal timer reaches 0).
     */
    private void cancelBuyerPendingTrades(GameSession session, String username, String reason) {
        if (session == null || !session.isActive() || username == null || username.isBlank()) {
            return;
        }
        String targetNormalized = normalizeUsername(username);
        for (LetterTradeOffer offer : new ArrayList<>(session.getActiveTradeOffers().values())) {
            if (offer != null && offer.isPending() && targetNormalized.equals(normalizeUsername(offer.getBuyerUsername()))) {
                LetterTradeOffer expired = session.expireTradeOffer(offer.getOfferId());
                if (expired != null) {
                    cancelTradeTimeout(expired.getOfferId());
                    tradeEligibleOpponents.remove(expired.getOfferId());
                    System.out.println("[Trade] Cancelled buyer offer " + expired.getOfferId() + ": " + reason);
                    broadcastToMatchPlayers(Protocol.buildTradeExpired(
                            expired.getOfferId(),
                            expired.getBuyerUsername(),
                            expired.getRequestedLetter(),
                            reason
                    ));
                }
            }
        }
    }

    /**
     * Re-checks all pending trade offers in the active session and immediately expires any offer
     * that no longer has at least one eligible opponent (active in match, connected, time > 0,
     * possessing the requested letter, and not having ignored the offer).
     */
    private void revalidatePendingTrades(GameSession session) {
        if (session == null || !session.isActive()) {
            return;
        }
        for (LetterTradeOffer offer : new ArrayList<>(session.getActiveTradeOffers().values())) {
            if (offer == null || !offer.isPending()) {
                continue;
            }
            boolean anyEligibleOpponent = false;
            Character requestedLetter = offer.getRequestedLetter();
            for (Map.Entry<String, ClientHandler> entry : lobbyClientsByUsername.entrySet()) {
                String candidateName = entry.getKey();
                ClientHandler candidateHandler = entry.getValue();
                if (candidateHandler == null || !candidateHandler.isConnected()) {
                    continue;
                }
                if (!activeMatchPlayers.contains(normalizeUsername(candidateName))) {
                    continue;
                }
                if (candidateName.equalsIgnoreCase(offer.getBuyerUsername())) {
                    continue;
                }
                if (isPlayerTimeUp(candidateName)) {
                    continue;
                }
                if (offer.isIgnoredBy(candidateName)) {
                    continue;
                }
                if (session.getPlayerBoard(candidateName).contains(requestedLetter)) {
                    anyEligibleOpponent = true;
                    break;
                }
            }
            if (!anyEligibleOpponent) {
                LetterTradeOffer expired = session.expireTradeOffer(offer.getOfferId());
                if (expired != null) {
                    cancelTradeTimeout(expired.getOfferId());
                    tradeEligibleOpponents.remove(expired.getOfferId());
                    String reason = "No eligible opponents remaining";
                    System.out.println("[Trade] Offer " + expired.getOfferId() + " expired early: " + reason);
                    broadcastToMatchPlayers(Protocol.buildTradeExpired(
                            expired.getOfferId(),
                            expired.getBuyerUsername(),
                            expired.getRequestedLetter(),
                            reason
                    ));
                }
            }
        }
    }

    private static String normalizeUsername(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ENGLISH);
    }

    public synchronized void handleLeave(String username, ClientHandler handler) {
        if (username != null && !username.isBlank()) {
            String trimmed = username.trim();
            lobbyClientsByUsername.entrySet().removeIf(e ->
                    e.getKey().equalsIgnoreCase(trimmed) && (handler == null || e.getValue() == handler));
            System.out.println("[Lobby] Player left: " + trimmed);
            removePlayerFromActiveMatch(trimmed, "left the lobby");
        }
        if (handler != null) {
            clients.remove(handler);
        }
        broadcastLobbyUsers();
    }

    /**
     * Called when a client socket closes or disconnects.
     */
    public synchronized void removeClientHandler(ClientHandler handler) {
        if (handler == null) {
            return;
        }
        clients.remove(handler);
        String user = handler.getUsername();
        if (user != null && !user.isBlank()) {
            boolean removed = lobbyClientsByUsername.entrySet().removeIf(e ->
                    e.getKey().equalsIgnoreCase(user) && e.getValue() == handler);
            if (removed) {
                System.out.println("[Lobby] Removed disconnected player: " + user);
                removePlayerFromActiveMatch(user, "disconnected");
                broadcastLobbyUsers();
            }
        }
    }

    /**
     * Concludes the active match, determines the winner (handling 0-score and tie scenarios),
     * updates player stats and match history in SQLite via {@link UserDAO} and {@link MatchDAO},
     * and broadcasts {@code MATCH_ENDED}.
     */
    public synchronized void endMatch() {
        GameSession session = this.activeSession;
        if (session == null || !session.isActive()) {
            return;
        }
        session.setActive(false);
        cancelCurrentTimer();
        cancelAllTradeTimeouts();

        List<PlayerScore> leaderboard = session.getSortedLeaderboard();
        String winnerUsername = "None (No Words Found)";
        int winnerScore = 0;
        List<String> tiedWinners = new ArrayList<>();

        if (!leaderboard.isEmpty()) {
            PlayerScore top = leaderboard.get(0);
            if (top.getScore() <= 0) {
                winnerUsername = "None (No Words Found)";
                winnerScore = 0;
            } else {
                winnerScore = top.getScore();
                for (PlayerScore ps : leaderboard) {
                    if (ps.getScore() == winnerScore) {
                        tiedWinners.add(ps.getUsername());
                    }
                }
                if (tiedWinners.size() > 1) {
                    winnerUsername = "Tie: " + String.join(" & ", tiedWinners);
                } else {
                    winnerUsername = top.getUsername();
                }
            }
        }

        // Persist player statistics and match record to SQLite
        try {
            for (PlayerScore ps : leaderboard) {
                boolean isWinner = winnerScore > 0 && tiedWinners.stream()
                        .anyMatch(w -> w.equalsIgnoreCase(ps.getUsername()));
                userDAO.updateUserStats(ps.getUsername(), ps.getScore(), isWinner);
            }
            if (!leaderboard.isEmpty()) {
                String summary = session.buildPlayersSummary();
                matchDAO.saveMatch(winnerUsername, winnerScore, summary);
            }
        } catch (Exception e) {
            System.err.println("[GameServer] Error saving match results to SQLite: " + e.getMessage());
        }

        List<String> missedWords = session.getMissedHighValueWords(5);
        String matchEndedMsg = Protocol.buildMatchEnded(winnerUsername, winnerScore, missedWords);

        System.out.println("[Match] Match Ended! Winner: " + winnerUsername + " (" + winnerScore + " pts) | Missed Words: " + missedWords);
        broadcastToMatchPlayers(matchEndedMsg);
        activeMatchPlayers.clear();
        playerRemainingSeconds.clear();
        this.remainingSeconds.set(0);
        this.activeSession = null;
        if (rmiServerManager != null) {
            rmiServerManager.setActiveGameSession(null);
        }
    }

    private void cancelCurrentTimer() {
        if (timerTask != null && !timerTask.isDone()) {
            timerTask.cancel(false);
        }
        timerTask = null;
    }

    private void cancelTradeTimeout(String offerId) {
        if (offerId == null || offerId.isBlank()) {
            return;
        }
        ScheduledFuture<?> future = tradeTimeoutTasks.remove(offerId.trim());
        if (future != null && !future.isDone()) {
            future.cancel(false);
        }
    }

    private void cancelAllTradeTimeouts() {
        for (ScheduledFuture<?> future : tradeTimeoutTasks.values()) {
            if (future != null && !future.isDone()) {
                future.cancel(false);
            }
        }
        tradeTimeoutTasks.clear();
        tradeEligibleOpponents.clear();
    }

    private boolean isPlayerEligibleForHint(String username) {
        if (username == null || username.isBlank()) {
            return false;
        }
        return activeMatchPlayers.contains(normalizeUsername(username)) && !isPlayerTimeUp(username);
    }

    private boolean isPlayerTimeUp(String username) {
        if (username == null || username.isBlank()) {
            return false;
        }
        AtomicInteger timer = playerRemainingSeconds.get(normalizeUsername(username));
        return timer != null && timer.get() <= 0;
    }

    public int getPlayerRemainingSeconds(String username) {
        if (username == null || username.isBlank()) {
            return 0;
        }
        AtomicInteger timer = playerRemainingSeconds.get(normalizeUsername(username));
        return timer != null ? Math.max(0, timer.get()) : 0;
    }

    private int computeMaxRemainingSeconds() {
        int maxRemaining = 0;
        for (String normalizedUser : activeMatchPlayers) {
            AtomicInteger timer = playerRemainingSeconds.get(normalizedUser);
            if (timer != null && timer.get() > maxRemaining) {
                maxRemaining = timer.get();
            }
        }
        return maxRemaining;
    }

    private void broadcastPersonalTimerTicks(int maxRemaining) {
        for (Map.Entry<String, ClientHandler> entry : lobbyClientsByUsername.entrySet()) {
            ClientHandler client = entry.getValue();
            String normalizedUser = normalizeUsername(entry.getKey());
            if (client != null && client.isConnected() && activeMatchPlayers.contains(normalizedUser)) {
                int myRemaining = getPlayerRemainingSeconds(entry.getKey());
                client.sendMessage(Protocol.buildTimerTick(myRemaining, maxRemaining));
            }
        }
    }

    private ClientHandler findClientByUsername(String username) {
        if (username == null || username.isBlank()) {
            return null;
        }
        String trimmed = username.trim();
        ClientHandler exact = lobbyClientsByUsername.get(trimmed);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, ClientHandler> entry : lobbyClientsByUsername.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(trimmed)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * Broadcasts a protocol message to all connected clients.
     */
    public void broadcast(String message) {
        if (message == null) {
            return;
        }
        for (ClientHandler client : clients) {
            if (client != null && client.isConnected()) {
                client.sendMessage(message);
            }
        }
    }

    /**
     * Broadcasts a protocol message only to authenticated players currently in the lobby.
     */
    public void broadcastToLobby(String message) {
        if (message == null) {
            return;
        }
        for (ClientHandler client : lobbyClientsByUsername.values()) {
            if (client != null && client.isConnected()) {
                client.sendMessage(message);
            }
        }
    }

    /**
     * Broadcasts a match-specific message only to players still active in the current match.
     */
    public void broadcastToMatchPlayers(String message) {
        if (message == null) {
            return;
        }
        for (Map.Entry<String, ClientHandler> entry : lobbyClientsByUsername.entrySet()) {
            ClientHandler client = entry.getValue();
            if (client != null && client.isConnected() && activeMatchPlayers.contains(normalizeUsername(entry.getKey()))) {
                client.sendMessage(message);
            }
        }
    }

    private void broadcastLobbyUsers() {
        List<String> usernames = new ArrayList<>(lobbyClientsByUsername.keySet());
        Collections.sort(usernames, String.CASE_INSENSITIVE_ORDER);
        broadcastToLobby(Protocol.buildLobbyUsers(usernames));
    }

    private void broadcastScoreboardUpdate(GameSession session) {
        if (session != null) {
            broadcastToMatchPlayers(Protocol.buildScoreboardUpdate(session.getSortedLeaderboard()));
        }
    }

    /**
     * Stops the active match timer, closes all client connections, closes the {@link ServerSocket},
     * and stops the RMI server.
     */
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        cancelCurrentTimer();
        cancelAllTradeTimeouts();
        timerScheduler.shutdownNow();

        GameSession session = this.activeSession;
        if (session != null) {
            session.setActive(false);
            this.activeSession = null;
        }
        activeMatchPlayers.clear();
        playerRemainingSeconds.clear();
        lobbyClientsByUsername.clear();

        List<ClientHandler> toDisconnect = new ArrayList<>(clients);
        clients.clear();
        for (ClientHandler client : toDisconnect) {
            client.disconnect();
        }

        clientThreadPool.shutdownNow();

        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }

        if (rmiServerManager != null && rmiServerManager.isRunning()) {
            rmiServerManager.stop();
        }
        System.out.println("[GameServer] Server shut down cleanly.");
    }

    public GameSession getActiveSession() {
        return activeSession;
    }

    public synchronized void setActiveSession(GameSession activeSession) {
        this.activeSession = activeSession;
        cancelAllTradeTimeouts();
        activeMatchPlayers.clear();
        playerRemainingSeconds.clear();
        if (activeSession != null) {
            for (String player : activeSession.getPlayerScores().keySet()) {
                String normalized = normalizeUsername(player);
                activeMatchPlayers.add(normalized);
                playerRemainingSeconds.put(normalized, new AtomicInteger(matchDurationSeconds));
            }
        }
        if (rmiServerManager != null) {
            rmiServerManager.setActiveGameSession(activeSession);
        }
    }

    public int getTcpPort() {
        return tcpPort;
    }

    public boolean isRunning() {
        return running;
    }

    public Set<String> getLobbyUsernames() {
        return Collections.unmodifiableSet(lobbyClientsByUsername.keySet());
    }

    public RmiServerManager getRmiServerManager() {
        return rmiServerManager;
    }

    /**
     * Detects the machine's primary non-loopback LAN IPv4 address so remote clients on the same
     * Wi-Fi/LAN can connect to Java RMI stubs without hitting 127.0.0.1 or virtual adapters.
     */
    public static String detectLanIpv4Address() {
        String fallbackSiteLocal = null;
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) {
                    continue;
                }
                String displayName = (nif.getDisplayName() != null ? nif.getDisplayName() : nif.getName()).toLowerCase(Locale.ENGLISH);
                boolean looksVirtual = displayName.contains("virtual")
                        || displayName.contains("vmware")
                        || displayName.contains("vbox")
                        || displayName.contains("hyper-v")
                        || displayName.contains("wsl")
                        || displayName.contains("docker")
                        || displayName.contains("vpn")
                        || displayName.contains("tailscale")
                        || displayName.contains("zerotier");

                Enumeration<InetAddress> addresses = nif.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress addr = addresses.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && addr.isSiteLocalAddress()) {
                        if (!looksVirtual) {
                            return addr.getHostAddress();
                        }
                        if (fallbackSiteLocal == null) {
                            fallbackSiteLocal = addr.getHostAddress();
                        }
                    }
                }
            }
            if (fallbackSiteLocal != null) {
                return fallbackSiteLocal;
            }
            InetAddress localHost = InetAddress.getLocalHost();
            if (localHost != null && !localHost.isLoopbackAddress()) {
                return localHost.getHostAddress();
            }
        } catch (Exception ignored) {
        }
        return "localhost";
    }

    /**
     * Main entry point to start both the Java RMI Registry/Services and the Multithreaded TCP Socket Server.
     */
    public static void main(String[] args) {
        if (System.getProperty("java.rmi.server.hostname") == null
                || System.getProperty("java.rmi.server.hostname").isBlank()) {
            String detectedIp = detectLanIpv4Address();
            if (detectedIp != null && !detectedIp.isBlank()
                    && !"127.0.0.1".equals(detectedIp)
                    && !"localhost".equalsIgnoreCase(detectedIp)) {
                System.setProperty("java.rmi.server.hostname", detectedIp);
            }
        }

        ConfigManager config = ConfigManager.getInstance();
        int tcpPort = config.getTcpPort();
        int rmiPort = config.getRmiPort();
        int duration = config.getMatchDurationSeconds();

        if (args != null && args.length >= 1) {
            tcpPort = Protocol.parseIntSafe(args[0], tcpPort);
        }
        if (args != null && args.length >= 2) {
            rmiPort = Protocol.parseIntSafe(args[1], rmiPort);
        }

        DatabaseManager.getInstance().initializeDatabase();
        UserDAO userDAO = new UserDAO();
        MatchDAO matchDAO = new MatchDAO();
        RmiServerManager rmiManager = new RmiServerManager(rmiPort, userDAO, matchDAO);

        GameServer server = new GameServer(tcpPort, duration, userDAO, matchDAO, rmiManager);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "WordHunt-ShutdownHook"));

        try {
            server.start();
        } catch (IOException e) {
            System.err.println("[GameServer] Fatal error starting server: " + e.getMessage());
            e.printStackTrace();
        }
    }
}
