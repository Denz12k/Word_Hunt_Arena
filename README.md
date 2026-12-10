# Word Hunt Arena — Multiplayer Real-Time Word Game

**Course:** SE 360 (Advanced Topics in Java Programming Language)  
**Java Version:** Java 17+  
**Build & Test Tool:** Apache Maven + JUnit 5 (Jupiter)  
**GUI Framework:** Java Swing (No JavaFX)

---

## 1. Project Overview

**Word Hunt Arena** is a real-time multiplayer desktop word game built in Java. Multiple players connect to a central server over the local network (or multiple windows on the same machine), enter a live lobby with chat, personal match history, and global leaderboards, and compete in fast-paced **120-second (2-minute)** word-hunting matches on a shared **12-letter starting board** (guaranteed at least 4 vowels and 8 high-utility consonants) with per-player personal letter pools.

### Core Gameplay Rules
- **First-Come, First-Served Word Locking:** The first player to submit a valid English word (minimum 3 letters, validated against a **41,236-word** English dictionary) formed from their personal letter pool claims and locks that word for the entire room. If another player submits the same word even a millisecond later, the server rejects it (`ALREADY_CLAIMED`).
- **Dynamic Scoring & Length Bonuses:** Each letter has a Scrabble-style difficulty value (`A,E,I,O,U=1` up to `Q,Z=10`). Using the Java Reflection API and custom runtime annotations (`@ScoringRuleInfo`), `LengthBonusRule` awards **+5 bonus points** for 5-letter words and **+10 bonus points** for 6+ letter words.
- **4-Choose-3 Tactical Power-Up Budget (`@PowerUpInfo`):** Each player may use **at most 3 out of 4** tactical power-ups per match (each usable once); using a 3rd power-up automatically locks the remaining 4th (`Limit (3/3)`):
  - **[Hint] (RMI):** Calls `HintRemoteService.requestHint(username)` over Java RMI (guarded by active-match & remaining-time eligibility validation) to reveal the first and last letters of an unclaimed high-value word (e.g., `S _ _ _ _ M`).
  - **[2x Score]:** Doubles the total points (including length bonus) of the player's next valid word.
  - **[+30s Extra Time]:** Adds **+30 seconds** of personal overtime to the player's own countdown clock. Players whose own timer reaches `0s` while opponents are still in Extra Time are locked into a waiting state (`0s — Waiting for Extra Time (Xs)...`) until all players finish.
  - **[Free Letter]:** Grants a random letter not currently on the player's board into a dedicated **`Bonus: [ X (Yp) ]`** slot and adds it to their personal letter pool.
- **Unlimited `[Shuffle Board]`:** Located on the 12-letter board header bar and usable unlimited times (outside the 4-choose-3 budget), rearranging tiles while preserving each tile's `+1` trade badge and crossed-out state.
- **Real-Time Letter Trading (1 Successful Trade per Match):**
  - A player (buyer) can request 1 copy of any starting board letter and offer **5–25 bonus points** (`15-second` expiration timeout; unaccepted/expired offers do **not** burn the buyer's trade right).
  - Opponents who possess the letter receive a **non-blocking inline notification banner** (FIFO queue for concurrent offers) with `Accept (+Xp)` and `Ignore`.
  - **First-to-Accept Wins Atomically:** Protected by `synchronized` locking, only the first seller succeeds: the seller receives `+X` bonus points and their tile is crossed out (or `+1` badge decremented), while the buyer loses **0 points** and gains a green **`+1`** badge on that letter tile without breaking the symmetric 2x6 grid.
- **Match Lifecycle & Tie/0-Score Handling:** Players can leave an ongoing match back to the lobby (`LEAVE_MATCH`, automatically cancelling any pending trade offers they opened); the match continues as long as at least one player remains, and terminates immediately if all players leave. End-of-match scoring accurately handles ties (`Tie: Player1 & Player2`) and 0-point matches (`None (No Words Found)`).

---

## 2. SE 360 Advanced Java Topics & Architecture Mapping

| SE 360 Topic | Implementation Details | Key Classes |
| :--- | :--- | :--- |
| **Java Swing (Desktop GUI)** | Multi-screen desktop UI using `CardLayout` (`LoginPanel`, `LobbyPanel`, `GameArenaPanel`, `ResultDialog`), symmetric 2x6 custom `Graphics2D` letter tiles (`+1` buyer badges & crossed-out seller tiles), Bonus Letter slot, non-blocking FIFO incoming trade banner, personal overtime `JProgressBar`, live `JTable` scoreboards, and EDT-safe updates via `SwingWorker` and `SwingUtilities.invokeLater()`. | `MainClientApp`, `LoginPanel`, `LobbyPanel`, `GameArenaPanel`, `ResultDialog` |
| **Multithreading & Synchronization** | Server handles concurrent clients via `Executors.newCachedThreadPool()`. Per-player 120s/+30s countdown timers and 15s trade timeouts run on `ScheduledExecutorService`. Race conditions on word locking and concurrent trade acceptance are prevented using `synchronized` methods and `ConcurrentHashMap.putIfAbsent()`. Lock-ordering deadlocks are avoided via `AtomicBoolean` disconnect handling. | `GameServer`, `ClientHandler`, `GameSession`, `GameClient`, `PlayerScore`, `LetterTradeOffer` |
| **Socket Programming (TCP/IP)** | Custom pipe-delimited (`COMMAND\|payload`) full-duplex protocol over `ServerSocket` and `Socket` (port `5555`) with socket-bound identity enforcement, duplicate `JOIN_LOBBY` protection, and real-time commands (`JOIN_LOBBY`, `CHAT`, `START_MATCH`, `SUBMIT_WORD`, `ACTIVATE_2X`, `ACTIVATE_EXTRA_TIME`, `USE_FREE_LETTER`, `TRADE_OFFER`, `TRADE_ACCEPT`, `TRADE_IGNORE`, `LEAVE_MATCH`, `TIMER_TICK`, `WORD_LOCKED`, `SCOREBOARD_UPDATE`, `MATCH_ENDED`). | `GameServer`, `GameClient`, `ClientHandler`, `Protocol`, `ServerMessageListener` |
| **Java RMI (Remote Method Invocation)** | Three remote services bound to the RMI Registry (port `1099`): `AuthRemoteService` (login/register), `LeaderboardRemoteService` (top players & match history), and `HintRemoteService` (live match hint generation with active/time eligibility validator). DTOs (`User`, `MatchRecord`) implement `Serializable` with `transient` password hashes. | `AuthRemoteService`, `AuthRemoteServiceImpl`, `LeaderboardRemoteService`, `LeaderboardRemoteServiceImpl`, `HintRemoteService`, `HintRemoteServiceImpl`, `RmiServerManager`, `RmiClientHelper` |
| **Reflection API & Custom Annotations** | Runtime annotations `@PowerUpInfo` and `@ScoringRuleInfo` (`@Retention(RetentionPolicy.RUNTIME)`). `ReflectionRuleLoader` dynamically loads all 4 tactical Power-Ups (`HintPowerUp`, `DoubleScorePowerUp`, `ExtraTimePowerUp`, `FreeLetterPowerUp`) and `LengthBonusRule` via `Class.forName()`, inspects annotations, instantiates objects via `getDeclaredConstructor().newInstance()`, and invokes methods via `Method.invoke()`. | `PowerUpInfo`, `ScoringRuleInfo`, `ReflectionRuleLoader`, `HintPowerUp`, `DoubleScorePowerUp`, `ExtraTimePowerUp`, `FreeLetterPowerUp`, `LengthBonusRule` |
| **JDBC & SQLite Database (DAO Pattern)** | Relational schema (`users`, `match_history`, and `match_players` with `COLLATE NOCASE` unique usernames), parameterized `PreparedStatement` queries, malformed summary entry filtering, `INNER JOIN` match history isolation, and **SHA-256** password hashing (`MessageDigest`). | `DatabaseManager`, `UserDAO`, `MatchDAO` |
| **Collections, Generics & JSON I/O** | `HashSet<String>` for O(1) dictionary lookups (41,236 words), `HashMap<Character, Integer>` for letter scores, `ConcurrentHashMap<String, String>` for locked words, `CopyOnWriteArrayList` for connected clients, `ArrayDeque` FIFO trade offer queue, `PriorityQueue<PlayerScore>` (`Comparable<PlayerScore>`) for live leaderboard sorting, and Gson JSON I/O (`config.json`, `dictionary_en.json`). | `DictionaryManager`, `BoardGenerator`, `GameSession`, `PlayerScore`, `ConfigManager` |
| **JUnit 5 Unit & Integration Testing** | 6 test suites (**29 tests**) verifying board generation, dictionary lookups, 4-choose-3 reflection/power-up budget, Free Letter word submission, **10-thread word-lock & concurrent letter-trading `CountDownLatch` race tests**, ghost-buyer & case-insensitive protections, RMI eligibility guards, duplicate `JOIN_LOBBY` rejection, SQLite DAO malformed-summary & history isolation, and end-to-end TCP flows. | `BoardAndDictionaryTest`, `ScoreCalculatorAndReflectionTest`, `WordLockConcurrencyTest`, `NewMechanicsAndTradingTest`, `DatabaseDAOTest`, `RmiAndNetworkIntegrationTest` |

---

## 3. How to Build, Test, and Run

### Run All JUnit 5 Tests
```bash
mvn clean test
```

### Build Portable Single-File JAR (Recommended for LAN & Sharing)
```bash
mvn clean package
```
This runs all **29 JUnit 5 tests** and produces a self-contained portable Uber-JAR at **`target/WordHuntArena-all.jar`** (bundling all classes, `dictionary_en.json`, `config.json`, Gson, and SQLite JDBC — no Maven or extra libraries required on other computers, only Java 17+).

### Quick-Start Presentation Scripts (Windows)
1. **Start the Server:** Double-click **`run_server.bat`** (or run it from terminal). This starts both the **Java RMI Registry (Port 1099)** and the **TCP Socket Game Server (Port 5555)**, automatically detects your LAN IPv4 address for Java RMI (`java.rmi.server.hostname`), and prints **`LAN IP (Other PCs): <your-ip>`** in the console.
2. **Launch Players (Clients):** Double-click **`run_client.bat`** twice (or more) to open independent Swing Player windows side-by-side.
3. **Playing Across Multiple Laptops on the Same Wi-Fi / LAN:**
   - Send **`target/WordHuntArena-all.jar`** + **`run_client.bat`** (or your `WordHuntArena_Client_Portable.zip`) to any laptop with Java 17+.
   - On the server laptop, allow Java through Windows Defender Firewall when prompted.
   - On other laptops, extract the ZIP, double-click **`run_client.bat`** (or `WordHuntArena-all.jar`), enter the server's **`LAN IP`** (shown in the server console) into `Server IP / Host`, and log in!
4. **Play a Demo Match:**
   - Register/Login as **Player 1** and **Player 2** (or more).
   - Exchange messages in the **Live Lobby Chat**, then click **`>> START MATCH (120s)`**.
   - Race to submit words, test the **4-choose-3 Power-Ups** (`[Hint] (RMI)`, `[2x Score]`, `[+30s Time]`, `[Free Letter]`), unlimited **`[Shuffle Board]`**, and **Letter Trading**, and inspect the end-of-match summary dialog and updated RMI leaderboards.

---

## 4. Documentation & Reports (`Reports/`)
- `Reports/1_WordHuntArena_Genel_Proje_Raporu.pdf` — Complete project overview, gameplay rules, features, and Java technologies summary.
- `Reports/2_WordHuntArena_Calistirma_Kilavuzu.pdf` — Build, test, portable ZIP packaging, localhost, and multi-laptop LAN setup guide.
- `Reports/3_WordHuntArena_Kod_Agaci_ve_Java_Yapilari.pdf` — Full package/class directory tree and SE 360 Java concepts-to-code mapping for presentation Q&A.
