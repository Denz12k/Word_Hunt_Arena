package edu.ieu.se360.wordhunt.engine;

import edu.ieu.se360.wordhunt.config.ConfigManager;
import edu.ieu.se360.wordhunt.model.LetterTradeOffer;
import edu.ieu.se360.wordhunt.model.PlayerScore;
import edu.ieu.se360.wordhunt.reflection.FreeLetterPowerUp;
import edu.ieu.se360.wordhunt.reflection.HintPowerUp;
import edu.ieu.se360.wordhunt.reflection.PowerUp;
import edu.ieu.se360.wordhunt.reflection.ReflectionRuleLoader;
import edu.ieu.se360.wordhunt.reflection.ShufflePowerUp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Manages the live state of an active Word Hunt Arena match:
 * - 12-letter shared starting board ({@code List<Character>}) and per-player personal letter pools ({@code playerBoards})
 * - Thread-safe locked words map ({@code ConcurrentHashMap<String, String>}: Word -> Username)
 * - Thread-safe player scores map ({@code ConcurrentHashMap<String, PlayerScore>}) keyed by canonical lowercase username
 * - 4-choose-3 tactical power-up budget (Hint, Double Score, Extra Time, Free Letter)
 * - Thread-safe letter trading ({@link #createTradeOffer}, {@link #acceptTradeOffer}, {@link #ignoreTradeOffer}, {@link #expireTradeOffer})
 * - Synchronized word submission & validation ({@link #submitWord(String, String)})
 * - Live leaderboard sorted via {@link PriorityQueue} ({@link #getSortedLeaderboard()})
 * - Missed high-value words discovery ({@link #getMissedHighValueWords(int)})
 */
public class GameSession {
    private final List<Character> boardLetters;
    private final ConcurrentHashMap<String, List<Character>> playerBoards;
    private final ConcurrentHashMap<String, String> lockedWords;
    private final ConcurrentHashMap<String, PlayerScore> playerScores;
    private final ConcurrentHashMap<String, LetterTradeOffer> activeTradeOffers;
    private final AtomicLong tradeOfferSequence;
    private final DictionaryManager dictionaryManager;
    private final ScoreCalculator scoreCalculator;
    private final ReflectionRuleLoader ruleLoader;
    private final int minWordLength;
    private final int maxPowerUpsPerMatch;
    private final int extraTimeSeconds;
    private final int tradeOfferTimeoutSeconds;
    private final int minTradeOfferPoints;
    private final int maxTradeOfferPoints;
    private volatile boolean active;

    public GameSession() {
        this(new BoardGenerator().generateBoard(), DictionaryManager.getInstance(), new ScoreCalculator());
    }

    public GameSession(List<Character> boardLetters) {
        this(boardLetters, DictionaryManager.getInstance(), new ScoreCalculator());
    }

    public GameSession(List<Character> boardLetters, DictionaryManager dictionaryManager, ScoreCalculator scoreCalculator) {
        this.dictionaryManager = dictionaryManager != null ? dictionaryManager : DictionaryManager.getInstance();
        this.scoreCalculator = scoreCalculator != null ? scoreCalculator : new ScoreCalculator(this.dictionaryManager, new ReflectionRuleLoader());
        this.ruleLoader = this.scoreCalculator.getRuleLoader();

        List<Character> sourceBoard = boardLetters != null ? boardLetters : new BoardGenerator().generateBoard();
        this.boardLetters = new ArrayList<>(sourceBoard.size());
        for (Character ch : sourceBoard) {
            if (ch != null) {
                this.boardLetters.add(Character.toUpperCase(ch));
            }
        }

        this.playerBoards = new ConcurrentHashMap<>();
        this.lockedWords = new ConcurrentHashMap<>();
        this.playerScores = new ConcurrentHashMap<>();
        this.activeTradeOffers = new ConcurrentHashMap<>();
        this.tradeOfferSequence = new AtomicLong(0);

        ConfigManager cfg = ConfigManager.getInstance();
        int configuredMinLen = cfg.getMinWordLength();
        this.minWordLength = configuredMinLen > 0 ? configuredMinLen : 3;
        int configuredMaxPowerUps = cfg.getMaxPowerUpsPerMatch();
        this.maxPowerUpsPerMatch = configuredMaxPowerUps > 0 ? configuredMaxPowerUps : 3;
        int configuredExtraTime = cfg.getExtraTimeSeconds();
        this.extraTimeSeconds = configuredExtraTime > 0 ? configuredExtraTime : 30;
        int configuredTradeTimeout = cfg.getTradeOfferTimeoutSeconds();
        this.tradeOfferTimeoutSeconds = configuredTradeTimeout > 0 ? configuredTradeTimeout : 15;
        int configuredMinTradePts = cfg.getMinTradeOfferPoints();
        this.minTradeOfferPoints = configuredMinTradePts > 0 ? configuredMinTradePts : 5;
        int configuredMaxTradePts = cfg.getMaxTradeOfferPoints();
        this.maxTradeOfferPoints = configuredMaxTradePts >= this.minTradeOfferPoints ? configuredMaxTradePts : 25;

        this.active = true;
    }

    private static String normalizeUsernameKey(String username) {
        return username.trim().toLowerCase(Locale.ENGLISH);
    }

    /**
     * Registers a player in the active game session if not already present,
     * initializing their personal letter pool as a copy of the shared 12-letter starting board.
     * Map keys use canonical lowercase usernames while {@link PlayerScore#getUsername()} preserves original casing.
     */
    public synchronized PlayerScore addPlayer(String username) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Username cannot be null or blank");
        }
        String trimmed = username.trim();
        return ensurePlayerRegistered(trimmed);
    }

    private PlayerScore ensurePlayerRegistered(String trimmedUsername) {
        String key = normalizeUsernameKey(trimmedUsername);
        playerBoards.computeIfAbsent(key, k -> new ArrayList<>(boardLetters));
        return playerScores.computeIfAbsent(key, k -> new PlayerScore(trimmedUsername));
    }

    /**
     * Removes a player from the session and expires/removes all of their pending trade offers.
     */
    public synchronized void removePlayer(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        String key = normalizeUsernameKey(username);
        playerScores.remove(key);
        playerBoards.remove(key);

        Iterator<Map.Entry<String, LetterTradeOffer>> iterator = activeTradeOffers.entrySet().iterator();
        while (iterator.hasNext()) {
            LetterTradeOffer offer = iterator.next().getValue();
            if (offer != null && offer.isPending() && offer.isBuyer(username)) {
                offer.setStatus(LetterTradeOffer.Status.EXPIRED);
                iterator.remove();
            }
        }
    }

    /**
     * Returns an unmodifiable snapshot of the player's current personal letter pool.
     *
     * @param username the player's username
     * @return unmodifiable list of characters in the player's current pool, or empty list if not found
     */
    public synchronized List<Character> getPlayerBoard(String username) {
        if (username == null || username.isBlank()) {
            return Collections.emptyList();
        }
        List<Character> board = playerBoards.get(normalizeUsernameKey(username));
        if (board == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<>(board));
    }

    /**
     * Thread-safe word validation and locking method.
     * Validates:
     * 0. Username must not be null or blank, and match must be active.
     * 1. Is the word at least {@code minWordLength} (3) characters long? -> {@code TOO_SHORT}
     * 2. Can the word be formed from the player's current personal letter pool ({@code playerBoards})? -> {@code INVALID_LETTERS}
     * 3. Does the word exist in the dictionary {@code HashSet}? -> {@code NOT_IN_DICTIONARY}
     * 4. Was the word already claimed by another player ({@code ConcurrentHashMap.putIfAbsent})? -> {@code ALREADY_CLAIMED}
     * If all checks pass, locks the word, calculates the score (consuming 2x power-up if active),
     * updates the player's score, and returns {@code SUCCESS} with the points earned.
     *
     * @param username the player submitting the word
     * @param word     the candidate word
     * @return a {@link WordSubmissionResult} containing the status and points awarded
     */
    public synchronized WordSubmissionResult submitWord(String username, String word) {
        String rawNormalizedWord = word != null ? word.trim().toUpperCase(Locale.ENGLISH) : "";
        if (username == null || username.isBlank()) {
            return new WordSubmissionResult(
                    WordSubmissionResult.Status.INVALID_LETTERS,
                    rawNormalizedWord,
                    "",
                    0,
                    null,
                    "Username cannot be null or blank."
            );
        }
        String trimmedUser = username.trim();
        if (!active) {
            return new WordSubmissionResult(
                    WordSubmissionResult.Status.MATCH_ENDED,
                    rawNormalizedWord,
                    trimmedUser,
                    0,
                    null,
                    "Match is no longer active."
            );
        }

        String userKey = normalizeUsernameKey(trimmedUser);
        PlayerScore playerScore = ensurePlayerRegistered(trimmedUser);
        String canonicalUsername = playerScore.getUsername();
        List<Character> playerBoard = playerBoards.get(userKey);

        if (word == null) {
            return new WordSubmissionResult(
                    WordSubmissionResult.Status.TOO_SHORT,
                    "",
                    canonicalUsername,
                    0,
                    null,
                    "Word must be at least " + minWordLength + " letters long."
            );
        }

        String normalizedWord = rawNormalizedWord;

        // 1. Check minimum word length (at least 3 letters)
        if (normalizedWord.length() < minWordLength) {
            return new WordSubmissionResult(
                    WordSubmissionResult.Status.TOO_SHORT,
                    normalizedWord,
                    canonicalUsername,
                    0,
                    null,
                    "Word '" + normalizedWord + "' is too short (minimum " + minWordLength + " letters)."
            );
        }

        // 2. Check if the word can be formed from the player's current personal letter pool
        if (!dictionaryManager.canFormWord(normalizedWord, playerBoard)) {
            return new WordSubmissionResult(
                    WordSubmissionResult.Status.INVALID_LETTERS,
                    normalizedWord,
                    canonicalUsername,
                    0,
                    null,
                    "Word '" + normalizedWord + "' cannot be formed from the current board letters."
            );
        }

        // 3. Check if the word exists in the dictionary (HashSet O(1))
        if (!dictionaryManager.isValidWord(normalizedWord)) {
            return new WordSubmissionResult(
                    WordSubmissionResult.Status.NOT_IN_DICTIONARY,
                    normalizedWord,
                    canonicalUsername,
                    0,
                    null,
                    "Word '" + normalizedWord + "' is not in the dictionary."
            );
        }

        // 4. Check if the word was already claimed by someone (ConcurrentHashMap.putIfAbsent)
        String existingOwner = lockedWords.putIfAbsent(normalizedWord, canonicalUsername);
        if (existingOwner != null) {
            return new WordSubmissionResult(
                    WordSubmissionResult.Status.ALREADY_CLAIMED,
                    normalizedWord,
                    canonicalUsername,
                    0,
                    existingOwner,
                    "Word '" + normalizedWord + "' was already claimed by " + existingOwner + "!"
            );
        }

        // 5. Word is valid and newly claimed! Calculate score and update player stats
        boolean useDoubleScore = playerScore.isDoubleScoreActive();
        int earnedPoints = scoreCalculator.calculateWordScore(normalizedWord, useDoubleScore);
        if (useDoubleScore) {
            playerScore.setDoubleScoreActive(false);
        }
        playerScore.addPoints(earnedPoints);

        return new WordSubmissionResult(
                WordSubmissionResult.Status.SUCCESS,
                normalizedWord,
                canonicalUsername,
                earnedPoints,
                canonicalUsername,
                canonicalUsername + " claimed '" + normalizedWord + "' for +" + earnedPoints + " points!"
        );
    }

    /**
     * Activates the 2x Double Score power-up for the specified player
     * (once per match, within the 4-choose-3 tactical power-up budget).
     *
     * @param username the player's username
     * @return true if activated; false if already used or power-up budget exhausted
     */
    public synchronized boolean activateDoubleScorePowerUp(String username) {
        if (!active || username == null || username.isBlank()) {
            return false;
        }
        PlayerScore ps = ensurePlayerRegistered(username.trim());
        if (ps.isDoubleScoreUsed() || !ps.canUseMorePowerUps(maxPowerUpsPerMatch)) {
            return false;
        }
        ruleLoader.activatePowerUp("DOUBLE_SCORE", ps);
        ps.incrementPowerUpsUsed();
        return true;
    }

    /**
     * Uses the Hint power-up for the specified player
     * (once per match, within the 4-choose-3 tactical power-up budget) and returns a formatted hint
     * (e.g., {@code "S _ _ _ _ A"}) for an unclaimed valid word formable from the player's board.
     *
     * @param username the player's username
     * @return the formatted hint string, or null if unavailable, already used, or budget exhausted
     */
    public synchronized String useHintPowerUp(String username) {
        if (!active || username == null || username.isBlank()) {
            return null;
        }
        String key = normalizeUsernameKey(username);
        PlayerScore ps = playerScores.get(key);
        if (ps == null || ps.isHintUsed() || !ps.canUseMorePowerUps(maxPowerUpsPerMatch)) {
            return null;
        }
        List<Character> board = playerBoards.getOrDefault(key, boardLetters);
        List<String> missedWords = getMissedHighValueWords(board, 10);
        if (missedWords.isEmpty()) {
            return null;
        }
        ruleLoader.activatePowerUp("HINT", ps);
        ps.incrementPowerUpsUsed();
        int randomIndex = ThreadLocalRandom.current().nextInt(missedWords.size());
        return HintPowerUp.formatHint(missedWords.get(randomIndex));
    }

    /**
     * Activates the +30s Extra Time power-up for the specified player
     * (once per match, within the 4-choose-3 tactical power-up budget).
     *
     * @param username the player's username
     * @return true if activated; false if already used or power-up budget exhausted
     */
    public synchronized boolean activateExtraTimePowerUp(String username) {
        if (!active || username == null || username.isBlank()) {
            return false;
        }
        PlayerScore ps = ensurePlayerRegistered(username.trim());
        if (ps.isExtraTimeUsed() || !ps.canUseMorePowerUps(maxPowerUpsPerMatch)) {
            return false;
        }
        ruleLoader.activatePowerUp("EXTRA_TIME", ps);
        ps.incrementPowerUpsUsed();
        return true;
    }

    /**
     * Uses the Free Letter power-up for the specified player
     * (once per match, within the 4-choose-3 tactical power-up budget).
     * Uses {@link FreeLetterPowerUp} loaded via Reflection to pick a random A-Z letter
     * not currently in the player's personal pool, adds it to {@code playerBoards},
     * stores it on {@link PlayerScore#setFreeLetter(Character)}, and returns it.
     *
     * @param username the player's username
     * @return the newly granted letter, or null if already used, budget exhausted, or no missing letters exist
     */
    public synchronized Character useFreeLetterPowerUp(String username) {
        if (!active || username == null || username.isBlank()) {
            return null;
        }
        String trimmed = username.trim();
        String key = normalizeUsernameKey(trimmed);
        PlayerScore ps = ensurePlayerRegistered(trimmed);
        if (ps.isFreeLetterUsed() || !ps.canUseMorePowerUps(maxPowerUpsPerMatch)) {
            return null;
        }
        List<Character> board = playerBoards.computeIfAbsent(key, k -> new ArrayList<>(boardLetters));

        FreeLetterPowerUp freeLetterPowerUp = null;
        PowerUp loaded = ruleLoader.getPowerUp("FREE_LETTER");
        if (loaded instanceof FreeLetterPowerUp) {
            freeLetterPowerUp = (FreeLetterPowerUp) loaded;
        }
        if (freeLetterPowerUp == null) {
            freeLetterPowerUp = new FreeLetterPowerUp();
        }

        Character chosen = freeLetterPowerUp.pickRandomMissingLetter(board);
        if (chosen == null) {
            return null;
        }

        ruleLoader.activatePowerUp("FREE_LETTER", ps);
        ps.incrementPowerUpsUsed();
        ps.setFreeLetter(chosen);
        board.add(chosen);
        return chosen;
    }

    /**
     * Unlimited board shuffle utility for the specified player.
     * Shuffle is NOT part of the 4-choose-3 tactical power-up budget.
     *
     * @param username the player's username
     * @return a shuffled copy of the player's current board letters, or null if match is inactive
     */
    public synchronized List<Character> useShufflePowerUp(String username) {
        if (!active || username == null || username.isBlank()) {
            return null;
        }
        String trimmed = username.trim();
        String key = normalizeUsernameKey(trimmed);
        ensurePlayerRegistered(trimmed);
        List<Character> targetBoard = playerBoards.getOrDefault(key, boardLetters);
        ShufflePowerUp helper = new ShufflePowerUp();
        return helper.shuffleLetters(targetBoard);
    }

    // ==================== LETTER TRADING ====================

    /**
     * Creates a new pending {@link LetterTradeOffer} for the specified buyer.
     * Rules:
     * - Buyer must not have already completed a trade ({@code tradeCompleted == false}).
     * - Buyer must not already have a {@code PENDING} trade offer.
     * - {@code offeredPoints} must be within [{@code minTradeOfferPoints}, {@code maxTradeOfferPoints}] (5..25).
     * - {@code letter} must be one of the letters present on the shared 12-letter starting board.
     *
     * @param buyer         the username of the player requesting the letter
     * @param letter        the requested character
     * @param offeredPoints the bonus points offered to the seller (5..25)
     * @return the newly created {@link LetterTradeOffer}, or {@code null} if validation fails
     */
    public synchronized LetterTradeOffer createTradeOffer(String buyer, char letter, int offeredPoints) {
        if (!active || buyer == null || buyer.isBlank()) {
            return null;
        }
        String trimmedBuyer = buyer.trim();
        PlayerScore buyerScore = ensurePlayerRegistered(trimmedBuyer);

        if (buyerScore.isTradeCompleted()) {
            return null;
        }
        for (LetterTradeOffer existing : activeTradeOffers.values()) {
            if (existing.isPending() && existing.isBuyer(trimmedBuyer)) {
                return null;
            }
        }
        if (offeredPoints < minTradeOfferPoints || offeredPoints > maxTradeOfferPoints) {
            return null;
        }

        char upperLetter = Character.toUpperCase(letter);
        if (!boardLetters.contains(upperLetter)) {
            return null;
        }

        String offerId = "TRADE-" + tradeOfferSequence.incrementAndGet();
        LetterTradeOffer offer = new LetterTradeOffer(offerId, buyerScore.getUsername(), upperLetter, offeredPoints);
        activeTradeOffers.put(offerId, offer);
        return offer;
    }

    /**
     * Atomically accepts a pending {@link LetterTradeOffer} on behalf of {@code seller}.
     * First eligible seller to accept wins:
     * - Offer must be {@code PENDING} and not timed out ({@code tradeOfferTimeoutSeconds}).
     * - {@code seller} must not be the {@code buyer} (case-insensitive).
     * - Both {@code seller} and {@code buyer} must still be registered in the session.
     * - {@code seller} must have at least 1 copy of {@code requestedLetter} in their personal {@code playerBoards}.
     * On success:
     * - Offer status becomes {@code ACCEPTED} with {@code acceptedByUsername = seller}.
     * - 1 copy of {@code requestedLetter} is removed from {@code seller}'s board and added to {@code buyer}'s board.
     * - {@code seller} receives {@code offeredPoints} via {@link PlayerScore#addBonusPoints(int)}.
     * - {@code buyer} loses NO points, and {@code buyer}'s {@code tradeCompleted} is set to {@code true}.
     *
     * @param offerId the ID of the pending trade offer
     * @param seller  the username of the accepting seller
     * @return a {@link TradeAcceptResult} detailing the outcome
     */
    public synchronized TradeAcceptResult acceptTradeOffer(String offerId, String seller) {
        if (!active) {
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.MATCH_ENDED,
                    null, seller, null, '\0', 0,
                    "Match is no longer active."
            );
        }
        if (offerId == null || offerId.isBlank()) {
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.OFFER_NOT_FOUND,
                    null, seller, null, '\0', 0,
                    "Trade offer ID is missing."
            );
        }
        if (seller == null || seller.isBlank()) {
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.INVALID_PLAYER,
                    null, seller, null, '\0', 0,
                    "Seller username is invalid."
            );
        }

        String trimmedSeller = seller.trim();
        LetterTradeOffer offer = activeTradeOffers.get(offerId.trim());
        if (offer == null) {
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.OFFER_NOT_FOUND,
                    null, trimmedSeller, null, '\0', 0,
                    "Trade offer not found or already closed."
            );
        }
        if (!offer.isPending()) {
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.OFFER_NOT_PENDING,
                    offer, trimmedSeller, offer.getBuyerUsername(), offer.getRequestedLetter(), 0,
                    "Trade offer is no longer pending."
            );
        }

        // Enforce server-side expiration timeout even if scheduler has not fired yet
        if (System.currentTimeMillis() - offer.getCreatedAtMillis() >= tradeOfferTimeoutSeconds * 1000L) {
            offer.setStatus(LetterTradeOffer.Status.EXPIRED);
            activeTradeOffers.remove(offer.getOfferId());
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.OFFER_NOT_PENDING,
                    offer, trimmedSeller, offer.getBuyerUsername(), offer.getRequestedLetter(), 0,
                    "Trade offer has expired."
            );
        }

        if (offer.isBuyer(trimmedSeller)) {
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.SELF_TRADE_NOT_ALLOWED,
                    offer, trimmedSeller, offer.getBuyerUsername(), offer.getRequestedLetter(), 0,
                    "You cannot accept your own trade offer."
            );
        }

        String sellerKey = normalizeUsernameKey(trimmedSeller);
        PlayerScore sellerScore = playerScores.get(sellerKey);
        List<Character> sellerBoard = playerBoards.get(sellerKey);
        if (sellerScore == null || sellerBoard == null) {
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.INVALID_PLAYER,
                    offer, trimmedSeller, offer.getBuyerUsername(), offer.getRequestedLetter(), 0,
                    "Seller is not registered in this session."
            );
        }

        String buyerUsername = offer.getBuyerUsername();
        String buyerKey = buyerUsername != null ? normalizeUsernameKey(buyerUsername) : null;
        PlayerScore buyerScore = buyerKey != null ? playerScores.get(buyerKey) : null;
        List<Character> buyerBoard = buyerKey != null ? playerBoards.get(buyerKey) : null;
        if (buyerScore == null || buyerBoard == null) {
            offer.setStatus(LetterTradeOffer.Status.EXPIRED);
            activeTradeOffers.remove(offer.getOfferId());
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.INVALID_PLAYER,
                    offer, sellerScore.getUsername(), buyerUsername, offer.getRequestedLetter(), 0,
                    "Buyer is no longer in this session; trade offer expired."
            );
        }

        Character requested = offer.getRequestedLetter();
        int letterIndex = sellerBoard.indexOf(requested);
        if (letterIndex < 0) {
            return new TradeAcceptResult(
                    TradeAcceptResult.Status.INSUFFICIENT_LETTER,
                    offer, sellerScore.getUsername(), buyerScore.getUsername(), requested, 0,
                    "Seller does not have letter '" + requested + "' in their letter pool."
            );
        }

        // First-to-accept wins: mark ACCEPTED and remove from active offers
        String canonicalSeller = sellerScore.getUsername();
        String canonicalBuyer = buyerScore.getUsername();
        offer.setStatus(LetterTradeOffer.Status.ACCEPTED);
        offer.setAcceptedByUsername(canonicalSeller);
        activeTradeOffers.remove(offer.getOfferId());

        // Transfer 1 copy of requestedLetter from seller to buyer
        sellerBoard.remove(letterIndex);
        sellerScore.addBonusPoints(offer.getOfferedPoints());

        buyerBoard.add(requested);
        // Buyer does NOT lose points, but their single successful trade right is now consumed
        buyerScore.setTradeCompleted(true);

        return new TradeAcceptResult(
                TradeAcceptResult.Status.SUCCESS,
                offer,
                canonicalSeller,
                canonicalBuyer,
                requested,
                offer.getOfferedPoints(),
                canonicalSeller + " traded '" + requested + "' to " + canonicalBuyer + " for +" + offer.getOfferedPoints() + " bonus points!"
        );
    }

    /**
     * Records that {@code seller} chose to ignore the specified pending trade offer.
     * If all eligible opponents (other players who possess at least one copy of the requested letter)
     * have ignored the offer, the offer is expired early without consuming the buyer's trade right.
     *
     * @param offerId the trade offer ID
     * @param seller  the opponent ignoring the offer
     * @return {@code true} if the ignore was recorded; {@code false} if offer is not found/pending or seller is buyer
     */
    public synchronized boolean ignoreTradeOffer(String offerId, String seller) {
        if (offerId == null || offerId.isBlank() || seller == null || seller.isBlank()) {
            return false;
        }
        LetterTradeOffer offer = activeTradeOffers.get(offerId.trim());
        if (offer == null || !offer.isPending()) {
            return false;
        }
        String trimmedSeller = seller.trim();
        if (offer.isBuyer(trimmedSeller)) {
            return false;
        }

        offer.addIgnoredByUser(trimmedSeller);

        boolean anyRemainingEligible = false;
        Character requested = offer.getRequestedLetter();
        String buyerKey = offer.getBuyerUsername() != null ? normalizeUsernameKey(offer.getBuyerUsername()) : "";
        for (Map.Entry<String, List<Character>> entry : playerBoards.entrySet()) {
            String candidateKey = entry.getKey();
            if (candidateKey.equals(buyerKey)) {
                continue;
            }
            if (entry.getValue().contains(requested) && !offer.isIgnoredBy(candidateKey)) {
                anyRemainingEligible = true;
                break;
            }
        }
        if (!anyRemainingEligible) {
            offer.setStatus(LetterTradeOffer.Status.EXPIRED);
            activeTradeOffers.remove(offer.getOfferId());
        }
        return true;
    }

    /**
     * Expires the specified trade offer if it is still {@code PENDING} and removes it from active offers.
     * The buyer's {@code tradeCompleted} flag remains {@code false} so their trade right is NOT burned.
     *
     * @param offerId the trade offer ID
     * @return the expired {@link LetterTradeOffer}, or {@code null} if not found or already closed
     */
    public synchronized LetterTradeOffer expireTradeOffer(String offerId) {
        if (offerId == null || offerId.isBlank()) {
            return null;
        }
        LetterTradeOffer offer = activeTradeOffers.get(offerId.trim());
        if (offer == null || !offer.isPending()) {
            return null;
        }
        offer.setStatus(LetterTradeOffer.Status.EXPIRED);
        activeTradeOffers.remove(offer.getOfferId());
        return offer;
    }

    public LetterTradeOffer getActiveTradeOffer(String offerId) {
        if (offerId == null || offerId.isBlank()) {
            return null;
        }
        return activeTradeOffers.get(offerId.trim());
    }

    public Map<String, LetterTradeOffer> getActiveTradeOffers() {
        return Collections.unmodifiableMap(activeTradeOffers);
    }

    // ==================== LEADERBOARD & MISSED WORDS ====================

    /**
     * Returns the live leaderboard sorted from highest score to lowest using a {@link PriorityQueue}.
     *
     * @return ordered list of {@link PlayerScore} objects (descending by score)
     */
    public synchronized List<PlayerScore> getSortedLeaderboard() {
        if (playerScores.isEmpty()) {
            return Collections.emptyList();
        }
        PriorityQueue<PlayerScore> maxHeap = new PriorityQueue<>();
        maxHeap.addAll(playerScores.values());

        List<PlayerScore> sortedLeaderboard = new ArrayList<>(maxHeap.size());
        while (!maxHeap.isEmpty()) {
            sortedLeaderboard.add(maxHeap.poll());
        }
        return sortedLeaderboard;
    }

    /**
     * Finds the highest-scoring valid dictionary words that can be formed from the shared 12-letter board
     * but were NOT claimed by any player during the match.
     *
     * @param limit maximum number of missed words to return (e.g., 5)
     * @return list of unclaimed high-value words sorted by score descending
     */
    public List<String> getMissedHighValueWords(int limit) {
        return getMissedHighValueWords(boardLetters, limit);
    }

    private List<String> getMissedHighValueWords(List<Character> letters, int limit) {
        int effectiveLimit = limit > 0 ? limit : 5;
        List<String> allPossible = dictionaryManager.findAllPossibleWords(letters);
        if (allPossible.isEmpty()) {
            return Collections.emptyList();
        }

        Comparator<String> highValueComparator = Comparator
                .comparingInt((String w) -> scoreCalculator.calculateWordScore(w, false))
                .reversed()
                .thenComparing(Comparator.comparingInt(String::length).reversed())
                .thenComparing(Comparator.naturalOrder());

        PriorityQueue<String> missedQueue = new PriorityQueue<>(highValueComparator);
        for (String candidate : allPossible) {
            if (!lockedWords.containsKey(candidate)) {
                missedQueue.offer(candidate);
            }
        }

        List<String> result = new ArrayList<>(Math.min(effectiveLimit, missedQueue.size()));
        while (!missedQueue.isEmpty() && result.size() < effectiveLimit) {
            result.add(missedQueue.poll());
        }
        return result;
    }

    /**
     * Builds a formatted summary of all players and their scores (e.g. "Deniz: 45, Ali: 32")
     * suitable for storing in {@code match_history.players_summary}.
     */
    public String buildPlayersSummary() {
        List<PlayerScore> leaderboard = getSortedLeaderboard();
        if (leaderboard.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < leaderboard.size(); i++) {
            PlayerScore ps = leaderboard.get(i);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(ps.getUsername()).append(": ").append(ps.getScore());
        }
        return sb.toString();
    }

    public List<Character> getBoardLetters() {
        return Collections.unmodifiableList(boardLetters);
    }

    public Map<String, String> getLockedWords() {
        return Collections.unmodifiableMap(lockedWords);
    }

    public Map<String, PlayerScore> getPlayerScores() {
        return Collections.unmodifiableMap(playerScores);
    }

    public PlayerScore getPlayerScore(String username) {
        if (username == null || username.isBlank()) {
            return null;
        }
        return playerScores.get(normalizeUsernameKey(username));
    }

    public boolean isWordLocked(String word) {
        if (word == null) {
            return false;
        }
        return lockedWords.containsKey(word.trim().toUpperCase(Locale.ENGLISH));
    }

    public boolean isActive() {
        return active;
    }

    public synchronized void setActive(boolean active) {
        this.active = active;
    }

    public DictionaryManager getDictionaryManager() {
        return dictionaryManager;
    }

    public ScoreCalculator getScoreCalculator() {
        return scoreCalculator;
    }

    public int getMaxPowerUpsPerMatch() {
        return maxPowerUpsPerMatch;
    }

    public int getExtraTimeSeconds() {
        return extraTimeSeconds;
    }

    public int getTradeOfferTimeoutSeconds() {
        return tradeOfferTimeoutSeconds;
    }

    public int getMinTradeOfferPoints() {
        return minTradeOfferPoints;
    }

    public int getMaxTradeOfferPoints() {
        return maxTradeOfferPoints;
    }
}
