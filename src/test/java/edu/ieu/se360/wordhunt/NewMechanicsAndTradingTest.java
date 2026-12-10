package edu.ieu.se360.wordhunt;

import edu.ieu.se360.wordhunt.engine.DictionaryManager;
import edu.ieu.se360.wordhunt.engine.GameSession;
import edu.ieu.se360.wordhunt.engine.ScoreCalculator;
import edu.ieu.se360.wordhunt.engine.TradeAcceptResult;
import edu.ieu.se360.wordhunt.engine.WordSubmissionResult;
import edu.ieu.se360.wordhunt.model.LetterTradeOffer;
import edu.ieu.se360.wordhunt.model.PlayerScore;
import edu.ieu.se360.wordhunt.reflection.PowerUpInfo;
import edu.ieu.se360.wordhunt.reflection.ReflectionRuleLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * JUnit 5 Unit & Multithreaded Concurrency Tests for the new Word Hunt Arena mechanics:
 * <ul>
 *     <li>4-choose-3 Tactical Power-Up Budget (Hint, 2x Score, +30s Extra Time, Free Letter)</li>
 *     <li>Free Letter Power-Up personal pool expansion & valid word submission</li>
 *     <li>Thread-safe Letter Trading race condition ({@link CountDownLatch}) & single-trade-per-match lock</li>
 *     <li>Expired trade offers preserving the buyer's trade right</li>
 * </ul>
 */
@DisplayName("New Mechanics: 4-Choose-3 Power-Ups, Free Letter & Letter Trading Tests")
class NewMechanicsAndTradingTest {

    private DictionaryManager dictionaryManager;
    private ReflectionRuleLoader ruleLoader;
    private List<Character> fixedBoard;
    private GameSession gameSession;

    @BeforeEach
    void setUp() {
        dictionaryManager = DictionaryManager.getInstance();
        ruleLoader = new ReflectionRuleLoader();
        // 12 unique letters including U so any missing letter A-Z can form valid English words
        fixedBoard = Arrays.asList('S', 'T', 'O', 'N', 'E', 'A', 'R', 'U', 'I', 'L', 'C', 'P');
        gameSession = new GameSession(fixedBoard, dictionaryManager, new ScoreCalculator(dictionaryManager, ruleLoader));
    }

    @Test
    @DisplayName("ReflectionRuleLoader loads all 4 Power-Ups and GameSession enforces the Max 3 Power-Up budget")
    void testFourPowerUpsAndMaxThreeBudgetEnforcement() {
        // 1. Verify ReflectionRuleLoader loads all 4 tactical power-ups
        Map<String, PowerUpInfo> meta = ruleLoader.getAllPowerUpMetadata();
        assertEquals(4, meta.size(), "ReflectionRuleLoader must load exactly 4 tactical power-ups");
        assertTrue(meta.containsKey("HINT"));
        assertTrue(meta.containsKey("DOUBLE_SCORE"));
        assertTrue(meta.containsKey("EXTRA_TIME"));
        assertTrue(meta.containsKey("FREE_LETTER"));

        // 2. Player1 uses 3 power-ups -> 4th must be blocked
        gameSession.addPlayer("Player1");
        assertTrue(gameSession.activateDoubleScorePowerUp("Player1"), "1st power-up (2x Score) must succeed");
        assertTrue(gameSession.activateExtraTimePowerUp("Player1"), "2nd power-up (+30s Extra Time) must succeed");
        Character freeLetter = gameSession.useFreeLetterPowerUp("Player1");
        assertNotNull(freeLetter, "3rd power-up (Free Letter) must succeed");

        PlayerScore p1 = gameSession.getPlayerScore("Player1");
        assertEquals(3, p1.getPowerUpsUsedCount(), "Player1 must have 3 power-ups used");
        assertFalse(p1.canUseMorePowerUps(3), "Player1 must not be allowed a 4th power-up");

        // 4th power-up (Hint) must be denied
        assertNull(gameSession.useHintPowerUp("Player1"), "4th power-up (Hint) must be blocked after 3/3 budget is exhausted");
        assertFalse(p1.isHintUsed(), "Blocked 4th power-up must remain unused");
        assertEquals(3, p1.getPowerUpsUsedCount());

        // Unlimited shuffle must still work even after 3/3 power-up budget is exhausted
        List<Character> shuffled = gameSession.useShufflePowerUp("Player1");
        assertNotNull(shuffled, "Unlimited shuffle must still work after 3/3 tactical budget");
        assertEquals(13, shuffled.size(), "Shuffled personal board must include the 12 base letters + 1 free letter");

        // 3. Player2 uses a different combination of 3 -> Extra Time (4th) must be blocked
        gameSession.addPlayer("Player2");
        assertNotNull(gameSession.useHintPowerUp("Player2"), "Player2 1st power-up (Hint) must succeed");
        assertTrue(gameSession.activateDoubleScorePowerUp("Player2"), "Player2 2nd power-up (2x Score) must succeed");
        assertNotNull(gameSession.useFreeLetterPowerUp("Player2"), "Player2 3rd power-up (Free Letter) must succeed");
        assertFalse(gameSession.activateExtraTimePowerUp("Player2"), "Player2 4th power-up (Extra Time) must be blocked");
    }

    @Test
    @DisplayName("useFreeLetterPowerUp returns a missing letter and enables submitting a valid word containing it")
    void testFreeLetterGrantsMissingLetterAndAllowsWordSubmission() {
        gameSession.addPlayer("Alice");

        // Grant free letter
        Character granted = gameSession.useFreeLetterPowerUp("Alice");
        assertNotNull(granted, "useFreeLetterPowerUp must return a granted character");
        assertTrue(granted >= 'A' && granted <= 'Z', "Granted letter must be uppercase A-Z");
        assertFalse(fixedBoard.contains(granted), "Granted letter must NOT be present on the starting 12-letter board");

        List<Character> aliceBoard = gameSession.getPlayerBoard("Alice");
        assertEquals(13, aliceBoard.size(), "Alice's personal letter pool must grow from 12 to 13 letters");
        assertTrue(aliceBoard.contains(granted), "Alice's personal letter pool must contain the granted letter");
        assertEquals(granted, gameSession.getPlayerScore("Alice").getFreeLetter());

        // Find a valid dictionary word formable from Alice's updated pool that specifically uses the granted letter
        String targetWord = dictionaryManager.findAllPossibleWords(aliceBoard).stream()
                .filter(w -> w.indexOf(granted) >= 0)
                .findFirst()
                .orElse(null);
        assertNotNull(targetWord, "Dictionary must have at least one valid word using granted letter '" + granted + "'");

        // Verify that a player WITHOUT the free letter cannot submit this word
        gameSession.addPlayer("Bob");
        WordSubmissionResult bobAttempt = gameSession.submitWord("Bob", targetWord);
        assertEquals(WordSubmissionResult.Status.INVALID_LETTERS, bobAttempt.getStatus(),
                "Bob without the free letter must get INVALID_LETTERS for '" + targetWord + "'");

        // Verify that Alice WITH the free letter CAN validly claim this word
        WordSubmissionResult aliceAttempt = gameSession.submitWord("Alice", targetWord);
        assertEquals(WordSubmissionResult.Status.SUCCESS, aliceAttempt.getStatus(),
                "Alice must successfully submit '" + targetWord + "' using her granted free letter '" + granted + "'");
        assertTrue(aliceAttempt.getPointsAwarded() > 0);
    }

    @Test
    @DisplayName("Letter Trading Race Condition: Seller1 and Seller2 accept at the exact same millisecond -> only 1 wins!")
    void testLetterTradingConcurrentAcceptRaceCondition() throws Exception {
        gameSession.addPlayer("Buyer");
        gameSession.addPlayer("Seller1");
        gameSession.addPlayer("Seller2");

        // Buyer requests 'A' offering +10 bonus points
        LetterTradeOffer offer = gameSession.createTradeOffer("Buyer", 'A', 10);
        assertNotNull(offer, "Buyer's trade offer for 'A' (+10 pts) must be created");
        assertTrue(offer.isPending());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch readyLatch = new CountDownLatch(2);
        CountDownLatch startGun = new CountDownLatch(1);

        Callable<TradeAcceptResult> seller1Task = () -> {
            readyLatch.countDown();
            startGun.await();
            return gameSession.acceptTradeOffer(offer.getOfferId(), "Seller1");
        };
        Callable<TradeAcceptResult> seller2Task = () -> {
            readyLatch.countDown();
            startGun.await();
            return gameSession.acceptTradeOffer(offer.getOfferId(), "Seller2");
        };

        Future<TradeAcceptResult> future1 = executor.submit(seller1Task);
        Future<TradeAcceptResult> future2 = executor.submit(seller2Task);

        assertTrue(readyLatch.await(5, TimeUnit.SECONDS), "Both seller threads must reach the barrier");
        startGun.countDown();

        TradeAcceptResult res1 = future1.get(5, TimeUnit.SECONDS);
        TradeAcceptResult res2 = future2.get(5, TimeUnit.SECONDS);
        executor.shutdownNow();

        // Exactly ONE seller must win; the other must fail because the offer is already closed
        int successCount = (res1.isSuccess() ? 1 : 0) + (res2.isSuccess() ? 1 : 0);
        assertEquals(1, successCount, "Synchronized lock must allow ONLY 1 seller to win the trade race");

        String winningSeller = res1.isSuccess() ? "Seller1" : "Seller2";
        String losingSeller = res1.isSuccess() ? "Seller2" : "Seller1";
        TradeAcceptResult losingResult = res1.isSuccess() ? res2 : res1;

        assertTrue(
                losingResult.getStatus() == TradeAcceptResult.Status.OFFER_NOT_FOUND
                        || losingResult.getStatus() == TradeAcceptResult.Status.OFFER_NOT_PENDING,
                "Losing seller must get OFFER_NOT_FOUND or OFFER_NOT_PENDING, got: " + losingResult.getStatus()
        );

        // Verify winning seller gained +10 bonus points (without wordsFoundCount increase) and lost 'A'
        PlayerScore winnerScore = gameSession.getPlayerScore(winningSeller);
        assertEquals(10, winnerScore.getScore(), "Winning seller must receive +10 bonus points");
        assertEquals(0, winnerScore.getWordsFoundCount(), "Bonus trade points must not increment wordsFoundCount");
        long winnerACount = gameSession.getPlayerBoard(winningSeller).stream().filter(c -> c == 'A').count();
        assertEquals(0, winnerACount, "Winning seller must have lost their 'A' tile");

        // Verify losing seller was completely untouched
        PlayerScore loserScore = gameSession.getPlayerScore(losingSeller);
        assertEquals(0, loserScore.getScore(), "Losing seller must still have 0 points");
        long loserACount = gameSession.getPlayerBoard(losingSeller).stream().filter(c -> c == 'A').count();
        assertEquals(1, loserACount, "Losing seller must still retain their 'A' tile");

        // Verify buyer lost NO points, now owns 2 copies of 'A', and cannot open a 2nd trade offer
        PlayerScore buyerScore = gameSession.getPlayerScore("Buyer");
        assertEquals(0, buyerScore.getScore(), "Buyer's score must NOT decrease after a completed trade");
        assertTrue(buyerScore.isTradeCompleted(), "Buyer's single trade right must now be marked completed");
        long buyerACount = gameSession.getPlayerBoard("Buyer").stream().filter(c -> c == 'A').count();
        assertEquals(2, buyerACount, "Buyer must now possess 2 copies of 'A'");

        assertNull(gameSession.createTradeOffer("Buyer", 'E', 10),
                "Buyer must NOT be allowed to open a 2nd trade offer after completing one");
    }

    @Test
    @DisplayName("Expiring a trade offer does NOT burn the buyer's trade right and allows creating a new offer")
    void testExpiredTradeOfferDoesNotBurnBuyerTradeRight() {
        gameSession.addPlayer("Buyer");
        gameSession.addPlayer("Seller");

        LetterTradeOffer firstOffer = gameSession.createTradeOffer("Buyer", 'A', 10);
        assertNotNull(firstOffer, "First trade offer must be created");

        // Cannot create a second concurrent pending offer while first is still pending
        assertNull(gameSession.createTradeOffer("Buyer", 'E', 10),
                "Buyer cannot open a second offer while one is still pending");

        // Expire the first offer
        LetterTradeOffer expired = gameSession.expireTradeOffer(firstOffer.getOfferId());
        assertNotNull(expired);
        assertTrue(expired.isExpired(), "Expired offer status must be EXPIRED");
        assertFalse(gameSession.getPlayerScore("Buyer").isTradeCompleted(),
                "Expiring an unaccepted offer must NOT burn the buyer's trade right");

        // Buyer can now open a brand new offer!
        LetterTradeOffer secondOffer = gameSession.createTradeOffer("Buyer", 'E', 15);
        assertNotNull(secondOffer, "Buyer must be able to open a new trade offer after the previous one expired");
        assertTrue(secondOffer.isPending());
        assertEquals('E', secondOffer.getRequestedLetter());
        assertEquals(15, secondOffer.getOfferedPoints());
    }

    @Test
    @DisplayName("Ghost Buyer Protection: removing a buyer cancels their pending trade offer so opponents cannot accept it")
    void testGhostBuyerRemovalCancelsPendingTradeOffer() {
        gameSession.addPlayer("GhostBuyer");
        gameSession.addPlayer("Seller");

        LetterTradeOffer offer = gameSession.createTradeOffer("GhostBuyer", 'A', 15);
        assertNotNull(offer, "Pending trade offer should be created for GhostBuyer");
        assertTrue(offer.isPending());

        // Buyer leaves the match -> pending offer must be expired and removed
        gameSession.removePlayer("GhostBuyer");
        assertTrue(offer.isExpired(), "Pending trade offer must be marked EXPIRED when buyer leaves");
        assertNull(gameSession.getActiveTradeOffer(offer.getOfferId()), "Expired offer must be removed from activeTradeOffers");

        // Opponent attempting to accept the ghost buyer's offer must be rejected
        TradeAcceptResult result = gameSession.acceptTradeOffer(offer.getOfferId(), "Seller");
        assertFalse(result.isSuccess(), "Seller must NOT be able to accept a trade offer from a player who left");
        assertEquals(0, gameSession.getPlayerScore("Seller").getScore(), "Seller must not receive phantom bonus points");
        assertTrue(gameSession.getPlayerBoard("Seller").contains('A'), "Seller must retain their 'A' tile");
    }

    @Test
    @DisplayName("Case-Insensitive Security: 'Ali' and 'ali' do not create duplicate players and cannot self-trade")
    void testCaseInsensitivePlayerDeduplicationAndSelfTradePrevention() {
        PlayerScore first = gameSession.addPlayer("Ali");
        PlayerScore second = gameSession.addPlayer("ali");

        assertSame(first, second, "'Ali' and 'ali' must resolve to the exact same PlayerScore instance");
        assertEquals(1, gameSession.getPlayerScores().size(), "Session must contain only 1 player entry for 'Ali'/'ali'");

        LetterTradeOffer offer = gameSession.createTradeOffer("Ali", 'A', 10);
        assertNotNull(offer);

        // Attempting to accept own offer with different casing ("ali" / "ALI") must be blocked as SELF_TRADE_NOT_ALLOWED
        TradeAcceptResult selfLower = gameSession.acceptTradeOffer(offer.getOfferId(), "ali");
        assertEquals(TradeAcceptResult.Status.SELF_TRADE_NOT_ALLOWED, selfLower.getStatus(),
                "'ali' must be blocked from accepting 'Ali's trade offer");

        TradeAcceptResult selfUpper = gameSession.acceptTradeOffer(offer.getOfferId(), "ALI");
        assertEquals(TradeAcceptResult.Status.SELF_TRADE_NOT_ALLOWED, selfUpper.getStatus(),
                "'ALI' must be blocked from accepting 'Ali's trade offer");

        assertEquals(0, gameSession.getPlayerScore("Ali").getScore(), "No bonus points should be awarded on blocked self-trade");
        assertTrue(offer.isPending(), "Offer should remain pending after blocked self-trade attempt");
    }
}
