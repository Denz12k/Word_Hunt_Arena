package edu.ieu.se360.wordhunt.gui;

import edu.ieu.se360.wordhunt.config.ConfigManager;
import edu.ieu.se360.wordhunt.engine.DictionaryManager;
import edu.ieu.se360.wordhunt.model.PlayerScore;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import java.awt.*;
import java.awt.event.ActionListener;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Live 120-second Game Arena screen ({@code GameArenaPanel}) for Word Hunt Arena.
 * <ul>
 *     <li>Top Bar: Personal countdown {@link JProgressBar} (supports +30s personal overtime and waiting state),
 *         live status notification banner, and an inline non-blocking incoming trade offer banner.</li>
 *     <li>Center: Symmetric 2x6 12-Letter Board with unlimited {@code [Shuffle Board]} button,
 *         {@code Bonus: [ - ]} Free Letter slot, {@code +1} buyer badges, and crossed-out seller tiles;
 *         word submission controls; 4-choose-3 Power-Ups ({@code [Hint] (RMI)}, {@code [2x Score]},
 *         {@code [+30s Time]}, {@code [Free Letter]}); and a compact Letter Trading bar.</li>
 *     <li>Right: Live Match Scoreboard ({@link JTable}) and Locked Words feed ({@link DefaultListModel} + {@link JList}).</li>
 * </ul>
 */
public class GameArenaPanel extends JPanel {

    private static final Color COLOR_HINT = new Color(217, 119, 6);
    private static final Color COLOR_DOUBLE = new Color(225, 29, 72);
    private static final Color COLOR_EXTRA_TIME = new Color(79, 70, 229);
    private static final Color COLOR_FREE_LETTER = new Color(13, 148, 136);
    private static final Color COLOR_TRADE_PRIMARY = new Color(124, 58, 237);
    private static final Color COLOR_TRADE_BANNER_BG = new Color(254, 243, 199);
    private static final Color COLOR_TRADE_BANNER_BORDER = new Color(217, 119, 6);
    private static final Color COLOR_TRADE_BANNER_TEXT = new Color(120, 53, 15);

    private final MainClientApp mainApp;
    private final DictionaryManager dictionaryManager;

    // Top Bar Components
    private JPanel topCard;
    private JProgressBar timerProgressBar;
    private JLabel statusBannerLabel;
    private JLabel hintDisplayLabel;
    private JButton leaveMatchButton;

    // Inline Non-Blocking Incoming Trade Offer Banner (FIFO Queue for concurrent offers)
    private JPanel incomingTradeBanner;
    private JLabel incomingTradeLabel;
    private JButton acceptTradeButton;
    private JButton ignoreTradeButton;
    private final Deque<IncomingTradeOffer> incomingTradeQueue = new ArrayDeque<>();
    private IncomingTradeOffer currentIncomingOffer;

    // 12-Letter Board (2x6 Grid) + Top Bar Utilities (Bonus Letter Slot & Unlimited Shuffle)
    private final List<LetterTileButton> tileButtons = new ArrayList<>(12);
    private JButton bonusLetterButton;
    private JButton shuffleBoardButton;
    private Character grantedFreeLetter;
    private int matchDurationSeconds = 120;

    // Word Input Controls
    private JTextField wordInputField;
    private JButton submitWordButton;
    private JButton clearWordButton;

    // 4 Power-Ups + Max 3 Budget
    private JLabel powerUpsCountLabel;
    private JButton hintButton;
    private JButton doubleScoreButton;
    private JButton extraTimeButton;
    private JButton freeLetterButton;

    private int maxPowerUpsPerMatch = 3;
    private int powerUpsUsedCount = 0;
    private boolean hintUsed = false;
    private boolean doubleScoreUsed = false;
    private boolean extraTimeUsed = false;
    private boolean freeLetterUsed = false;
    private boolean controlsLocked = false;

    // Letter Trading Bar
    private JComboBox<Character> tradeLetterCombo;
    private JSpinner tradePointsSpinner;
    private JButton sendTradeButton;
    private boolean tradeCompleted = false;
    private String myPendingOfferId = null;
    private javax.swing.Timer pendingTradeCountdownTimer;
    private int pendingTradeSecondsLeft = 0;

    // Side Panels: Live Match Scoreboard & Locked Words List
    private DefaultTableModel liveScoreboardModel;
    private JTable liveScoreboardTable;

    private DefaultListModel<String> lockedWordsListModel;
    private JList<String> lockedWordsList;

    // Snapshot of latest scoreboard for ResultDialog
    private List<PlayerScore> latestLeaderboard = Collections.emptyList();

    public GameArenaPanel(MainClientApp mainApp) {
        this.mainApp = mainApp;
        this.dictionaryManager = DictionaryManager.getInstance();
        ConfigManager cfg = ConfigManager.getInstance();
        this.matchDurationSeconds = cfg.getMatchDurationSeconds() > 0 ? cfg.getMatchDurationSeconds() : 120;
        this.maxPowerUpsPerMatch = cfg.getMaxPowerUpsPerMatch() > 0 ? cfg.getMaxPowerUpsPerMatch() : 3;
        initUI();
    }

    private void initUI() {
        setLayout(new BorderLayout(16, 14));
        setBackground(MainClientApp.COLOR_BG);
        setBorder(new EmptyBorder(14, 18, 14, 18));

        // 1. Top Bar: Timer, Live Notification Banner & Inline Trade Offer Banner
        add(createTopTimerAndStatusPanel(), BorderLayout.NORTH);

        // 2. Center & Right Split: Center = 12-Letter Board + Input + Power-Ups + Trade Bar; Right = Live Scoreboard + Locked Words
        JSplitPane arenaSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                createCenterBoardAndInputPanel(),
                createRightLiveFeedPanel());
        arenaSplit.setResizeWeight(0.64);
        arenaSplit.setDividerLocation(700);
        arenaSplit.setDividerSize(8);
        arenaSplit.setBorder(null);
        arenaSplit.setOpaque(false);

        add(arenaSplit, BorderLayout.CENTER);
    }

    private JPanel createTopTimerAndStatusPanel() {
        topCard = new JPanel(new BorderLayout(0, 8));
        topCard.setBackground(MainClientApp.COLOR_CARD);
        topCard.setBorder(new CompoundBorder(
                new LineBorder(MainClientApp.COLOR_BORDER, 1, true),
                new EmptyBorder(12, 16, 12, 16)
        ));

        // Header line with Title + Hint display + Leave Match button
        JPanel headerRow = new JPanel(new BorderLayout(12, 0));
        headerRow.setOpaque(false);

        JLabel arenaTitle = new JLabel("[*] WORD HUNT ARENA — LIVE MATCH");
        arenaTitle.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 17));
        arenaTitle.setForeground(MainClientApp.COLOR_NAVY_HEADER);

        hintDisplayLabel = new JLabel("[Hint]: Available (1x)");
        hintDisplayLabel.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 14));
        hintDisplayLabel.setForeground(new Color(180, 83, 9));
        hintDisplayLabel.setHorizontalAlignment(SwingConstants.RIGHT);

        leaveMatchButton = MainClientApp.createPrimaryButton("<- Leave Match", MainClientApp.COLOR_DANGER);
        leaveMatchButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        leaveMatchButton.setBorder(new EmptyBorder(6, 12, 6, 12));
        leaveMatchButton.setToolTipText("Return to the Lobby immediately");
        leaveMatchButton.addActionListener(e -> mainApp.leaveActiveMatchToLobby());

        JPanel rightHeaderGroup = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        rightHeaderGroup.setOpaque(false);
        rightHeaderGroup.add(hintDisplayLabel);
        rightHeaderGroup.add(leaveMatchButton);

        headerRow.add(arenaTitle, BorderLayout.WEST);
        headerRow.add(rightHeaderGroup, BorderLayout.EAST);

        // 120s Countdown ProgressBar
        timerProgressBar = new JProgressBar(0, matchDurationSeconds);
        timerProgressBar.setValue(matchDurationSeconds);
        timerProgressBar.setStringPainted(true);
        timerProgressBar.setString(matchDurationSeconds + "s remaining");
        timerProgressBar.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 15));
        timerProgressBar.setForeground(MainClientApp.COLOR_PRIMARY);
        timerProgressBar.setBackground(new Color(226, 232, 240));
        timerProgressBar.setPreferredSize(new Dimension(100, 30));

        // Bottom stack inside topCard: Status Notification Banner + Inline Incoming Trade Offer Banner
        JPanel bannerStack = new JPanel();
        bannerStack.setLayout(new BoxLayout(bannerStack, BoxLayout.Y_AXIS));
        bannerStack.setOpaque(false);

        JPanel bannerBox = new JPanel(new BorderLayout());
        bannerBox.setBackground(MainClientApp.COLOR_NAVY_HEADER);
        bannerBox.setBorder(new EmptyBorder(8, 14, 8, 14));

        statusBannerLabel = new JLabel("[*] Match started! Form words of at least 3 letters from the 12 tiles below!");
        statusBannerLabel.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        statusBannerLabel.setForeground(Color.WHITE);
        statusBannerLabel.setHorizontalAlignment(SwingConstants.CENTER);
        bannerBox.add(statusBannerLabel, BorderLayout.CENTER);

        // Inline Non-Blocking Trade Offer Strip (never uses JOptionPane)
        incomingTradeBanner = new JPanel(new BorderLayout(12, 0));
        incomingTradeBanner.setBackground(COLOR_TRADE_BANNER_BG);
        incomingTradeBanner.setBorder(new CompoundBorder(
                new EmptyBorder(6, 0, 0, 0),
                new CompoundBorder(
                        new LineBorder(COLOR_TRADE_BANNER_BORDER, 2, true),
                        new EmptyBorder(6, 12, 6, 12)
                )
        ));
        incomingTradeBanner.setVisible(false);

        incomingTradeLabel = new JLabel("[TRADE] Incoming offer...");
        incomingTradeLabel.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        incomingTradeLabel.setForeground(COLOR_TRADE_BANNER_TEXT);

        JPanel tradeActionBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        tradeActionBtns.setOpaque(false);

        acceptTradeButton = MainClientApp.createPrimaryButton("Accept (+10p)", MainClientApp.COLOR_ACCENT_GREEN);
        acceptTradeButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        acceptTradeButton.setBorder(new EmptyBorder(5, 12, 5, 12));
        acceptTradeButton.setFocusable(false);
        acceptTradeButton.addActionListener(e -> acceptCurrentIncomingTrade());

        ignoreTradeButton = MainClientApp.createPrimaryButton("Ignore", new Color(100, 116, 139));
        ignoreTradeButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        ignoreTradeButton.setBorder(new EmptyBorder(5, 12, 5, 12));
        ignoreTradeButton.setFocusable(false);
        ignoreTradeButton.addActionListener(e -> ignoreCurrentIncomingTrade());

        tradeActionBtns.add(acceptTradeButton);
        tradeActionBtns.add(ignoreTradeButton);

        incomingTradeBanner.add(incomingTradeLabel, BorderLayout.CENTER);
        incomingTradeBanner.add(tradeActionBtns, BorderLayout.EAST);

        bannerStack.add(bannerBox);
        bannerStack.add(incomingTradeBanner);

        topCard.add(headerRow, BorderLayout.NORTH);
        topCard.add(timerProgressBar, BorderLayout.CENTER);
        topCard.add(bannerStack, BorderLayout.SOUTH);
        return topCard;
    }

    private JPanel createCenterBoardAndInputPanel() {
        JPanel centerContainer = new JPanel(new BorderLayout(0, 12));
        centerContainer.setOpaque(false);

        // 12-Letter Board Card (Symmetric 2x6 Grid)
        JPanel boardCard = new JPanel(new BorderLayout(0, 10));
        boardCard.setBackground(MainClientApp.COLOR_CARD);
        boardCard.setBorder(new CompoundBorder(
                new LineBorder(MainClientApp.COLOR_BORDER, 1, true),
                new EmptyBorder(12, 16, 14, 16)
        ));

        JPanel boardHeader = new JPanel(new BorderLayout(10, 0));
        boardHeader.setBackground(MainClientApp.COLOR_NAVY_HEADER);
        boardHeader.setBorder(new EmptyBorder(7, 12, 7, 10));

        JLabel boardTitle = new JLabel("[*] 12-LETTER BOARD (5L +5p, 6+L +10p)");
        boardTitle.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        boardTitle.setForeground(Color.WHITE);

        JPanel boardHeaderRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        boardHeaderRight.setOpaque(false);

        // Free Letter Bonus Slot
        bonusLetterButton = MainClientApp.createPrimaryButton("Bonus: [ - ]", new Color(71, 85, 105));
        bonusLetterButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        bonusLetterButton.setBorder(new EmptyBorder(5, 10, 5, 10));
        bonusLetterButton.setEnabled(false);
        bonusLetterButton.setToolTipText("Use the [Free Letter] power-up to unlock a bonus letter here!");
        bonusLetterButton.addActionListener(e -> {
            if (!wordInputField.isEnabled() || grantedFreeLetter == null) {
                return;
            }
            wordInputField.setText(wordInputField.getText() + grantedFreeLetter);
            wordInputField.requestFocusInWindow();
        });

        // Unlimited Shuffle Board button
        shuffleBoardButton = MainClientApp.createPrimaryButton("[Shuffle Board]", MainClientApp.COLOR_PRIMARY);
        shuffleBoardButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        shuffleBoardButton.setBorder(new EmptyBorder(5, 12, 5, 12));
        shuffleBoardButton.setToolTipText("Unlimited board shuffle — rearranges tiles while preserving +1 badges and crossed-out states");
        shuffleBoardButton.addActionListener(e -> triggerUnlimitedBoardShuffle());

        boardHeaderRight.add(bonusLetterButton);
        boardHeaderRight.add(shuffleBoardButton);

        boardHeader.add(boardTitle, BorderLayout.WEST);
        boardHeader.add(boardHeaderRight, BorderLayout.EAST);

        JPanel gridPanel = new JPanel(new GridLayout(2, 6, 10, 10));
        gridPanel.setOpaque(false);
        gridPanel.setBorder(new EmptyBorder(8, 2, 6, 2));

        tileButtons.clear();
        for (int i = 0; i < 12; i++) {
            LetterTileButton tile = new LetterTileButton('?', 1);
            tile.addActionListener(e -> {
                if (!wordInputField.isEnabled() || tile.isCrossedOut()) {
                    return;
                }
                char ch = tile.getLetter();
                if (ch >= 'A' && ch <= 'Z') {
                    wordInputField.setText(wordInputField.getText() + ch);
                    wordInputField.requestFocusInWindow();
                }
            });
            tileButtons.add(tile);
            gridPanel.add(tile);
        }

        boardCard.add(boardHeader, BorderLayout.NORTH);
        boardCard.add(gridPanel, BorderLayout.CENTER);

        // Bottom Controls Card: Word Input + 4 Power-Ups (Max 3) + Letter Trade Bar
        JPanel controlsCard = new JPanel();
        controlsCard.setLayout(new BoxLayout(controlsCard, BoxLayout.Y_AXIS));
        controlsCard.setBackground(MainClientApp.COLOR_CARD);
        controlsCard.setBorder(new CompoundBorder(
                new LineBorder(MainClientApp.COLOR_BORDER, 1, true),
                new EmptyBorder(12, 16, 12, 16)
        ));

        // Row 1: Word Input Row
        JPanel inputRow = new JPanel(new BorderLayout(10, 0));
        inputRow.setOpaque(false);
        inputRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));

        JLabel wordPrompt = new JLabel("Your Word:");
        wordPrompt.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 14));
        wordPrompt.setForeground(MainClientApp.COLOR_TEXT_DARK);

        wordInputField = new JTextField();
        wordInputField.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 19));
        wordInputField.setForeground(MainClientApp.COLOR_NAVY_HEADER);
        wordInputField.setBorder(new CompoundBorder(
                new LineBorder(MainClientApp.COLOR_PRIMARY, 2, true),
                new EmptyBorder(6, 12, 6, 12)
        ));

        JPanel submitBtnGroup = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        submitBtnGroup.setOpaque(false);

        clearWordButton = MainClientApp.createPrimaryButton("Clear", new Color(100, 116, 139));
        clearWordButton.setPreferredSize(new Dimension(78, 40));
        clearWordButton.addActionListener(e -> {
            wordInputField.setText("");
            wordInputField.requestFocusInWindow();
        });

        submitWordButton = MainClientApp.createPrimaryButton("Submit (Enter)", MainClientApp.COLOR_ACCENT_GREEN);
        submitWordButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 14));
        submitWordButton.setPreferredSize(new Dimension(160, 40));

        ActionListener submitAction = e -> submitCurrentWord();
        wordInputField.addActionListener(submitAction);
        submitWordButton.addActionListener(submitAction);

        submitBtnGroup.add(clearWordButton);
        submitBtnGroup.add(submitWordButton);

        inputRow.add(wordPrompt, BorderLayout.WEST);
        inputRow.add(wordInputField, BorderLayout.CENTER);
        inputRow.add(submitBtnGroup, BorderLayout.EAST);

        // Row 2: Power-Ups Section (4 buttons, max 3 budget)
        JPanel powerUpsHeaderRow = new JPanel(new BorderLayout());
        powerUpsHeaderRow.setOpaque(false);
        powerUpsHeaderRow.setBorder(new EmptyBorder(10, 0, 4, 0));
        powerUpsHeaderRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));

        JLabel powerUpsTitle = new JLabel("Tactical Power-Ups (Pick up to " + maxPowerUpsPerMatch + " of 4)");
        powerUpsTitle.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        powerUpsTitle.setForeground(MainClientApp.COLOR_TEXT_MUTED);

        powerUpsCountLabel = new JLabel("Power-Ups Used: 0 / " + maxPowerUpsPerMatch);
        powerUpsCountLabel.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        powerUpsCountLabel.setForeground(MainClientApp.COLOR_PRIMARY);

        powerUpsHeaderRow.add(powerUpsTitle, BorderLayout.WEST);
        powerUpsHeaderRow.add(powerUpsCountLabel, BorderLayout.EAST);

        JPanel powerUpsPanel = new JPanel(new GridLayout(1, 4, 10, 0));
        powerUpsPanel.setOpaque(false);
        powerUpsPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));

        hintButton = MainClientApp.createPrimaryButton("[Hint] (RMI)", COLOR_HINT);
        hintButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        hintButton.setPreferredSize(new Dimension(120, 40));
        hintButton.setToolTipText("Requests a first/last letter hint for an unclaimed high-value word via Java RMI");
        hintButton.addActionListener(e -> triggerHintPowerUp());

        doubleScoreButton = MainClientApp.createPrimaryButton("[2x Score]", COLOR_DOUBLE);
        doubleScoreButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        doubleScoreButton.setPreferredSize(new Dimension(120, 40));
        doubleScoreButton.setToolTipText("Doubles the points of your next valid claimed word");
        doubleScoreButton.addActionListener(e -> triggerDoubleScorePowerUp());

        extraTimeButton = MainClientApp.createPrimaryButton("[+30s Time]", COLOR_EXTRA_TIME);
        extraTimeButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        extraTimeButton.setPreferredSize(new Dimension(120, 40));
        extraTimeButton.setToolTipText("Adds +30 seconds of personal extra time to your match clock");
        extraTimeButton.addActionListener(e -> triggerExtraTimePowerUp());

        freeLetterButton = MainClientApp.createPrimaryButton("[Free Letter]", COLOR_FREE_LETTER);
        freeLetterButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        freeLetterButton.setPreferredSize(new Dimension(120, 40));
        freeLetterButton.setToolTipText("Grants a random letter not on your board into the Bonus slot");
        freeLetterButton.addActionListener(e -> triggerFreeLetterPowerUp());

        powerUpsPanel.add(hintButton);
        powerUpsPanel.add(doubleScoreButton);
        powerUpsPanel.add(extraTimeButton);
        powerUpsPanel.add(freeLetterButton);

        // Row 3: Compact Letter Trading Bar
        JPanel tradeBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        tradeBar.setBackground(new Color(248, 250, 252));
        tradeBar.setBorder(new CompoundBorder(
                new EmptyBorder(10, 0, 0, 0),
                new CompoundBorder(
                        new LineBorder(MainClientApp.COLOR_BORDER, 1, true),
                        new EmptyBorder(7, 10, 7, 10)
                )
        ));
        tradeBar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));

        JLabel tradeLabel = new JLabel("Request Letter:");
        tradeLabel.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        tradeLabel.setForeground(MainClientApp.COLOR_TEXT_DARK);

        tradeLetterCombo = new JComboBox<>();
        tradeLetterCombo.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        tradeLetterCombo.setPreferredSize(new Dimension(62, 30));

        JLabel offerPtsLabel = new JLabel("Offer Pts:");
        offerPtsLabel.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        offerPtsLabel.setForeground(MainClientApp.COLOR_TEXT_DARK);

        ConfigManager cfg = ConfigManager.getInstance();
        int minTradePts = cfg.getMinTradeOfferPoints() > 0 ? cfg.getMinTradeOfferPoints() : 5;
        int maxTradePts = cfg.getMaxTradeOfferPoints() >= minTradePts ? cfg.getMaxTradeOfferPoints() : 25;
        int initialTradePts = Math.min(Math.max(10, minTradePts), maxTradePts);
        tradePointsSpinner = new JSpinner(new SpinnerNumberModel(initialTradePts, minTradePts, maxTradePts, 1));
        tradePointsSpinner.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        tradePointsSpinner.setPreferredSize(new Dimension(66, 30));

        sendTradeButton = MainClientApp.createPrimaryButton("[Send Trade Offer (1x)]", COLOR_TRADE_PRIMARY);
        sendTradeButton.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        sendTradeButton.setBorder(new EmptyBorder(7, 14, 7, 14));
        sendTradeButton.setToolTipText("Offer bonus points to buy 1 copy of a board letter from an opponent (you lose 0 points!)");
        sendTradeButton.addActionListener(e -> triggerSendTradeOffer());

        tradeBar.add(tradeLabel);
        tradeBar.add(tradeLetterCombo);
        tradeBar.add(offerPtsLabel);
        tradeBar.add(tradePointsSpinner);
        tradeBar.add(sendTradeButton);

        controlsCard.add(inputRow);
        controlsCard.add(powerUpsHeaderRow);
        controlsCard.add(powerUpsPanel);
        controlsCard.add(tradeBar);

        centerContainer.add(boardCard, BorderLayout.CENTER);
        centerContainer.add(controlsCard, BorderLayout.SOUTH);
        return centerContainer;
    }

    private JPanel createRightLiveFeedPanel() {
        JPanel rightContainer = new JPanel(new GridLayout(2, 1, 0, 12));
        rightContainer.setOpaque(false);

        // Top: Live Match Scoreboard (JTable)
        JPanel scoreboardCard = new JPanel(new BorderLayout(0, 8));
        scoreboardCard.setBackground(MainClientApp.COLOR_CARD);
        scoreboardCard.setBorder(new CompoundBorder(
                new LineBorder(MainClientApp.COLOR_BORDER, 1, true),
                new EmptyBorder(12, 14, 12, 14)
        ));

        JPanel sbHeader = new JPanel(new BorderLayout());
        sbHeader.setBackground(MainClientApp.COLOR_NAVY_HEADER);
        sbHeader.setBorder(new EmptyBorder(8, 12, 8, 12));
        JLabel sbTitle = new JLabel("[*] Live Match Scoreboard");
        sbTitle.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 14));
        sbTitle.setForeground(Color.WHITE);
        sbHeader.add(sbTitle, BorderLayout.WEST);

        String[] cols = {"Rank", "Player", "Score", "Words"};
        liveScoreboardModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        liveScoreboardTable = new JTable(liveScoreboardModel);
        liveScoreboardTable.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        liveScoreboardTable.setRowHeight(26);
        liveScoreboardTable.setGridColor(new Color(226, 232, 240));
        liveScoreboardTable.setFillsViewportHeight(true);

        JTableHeader th = liveScoreboardTable.getTableHeader();
        th.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
        th.setBackground(new Color(241, 245, 249));
        th.setForeground(MainClientApp.COLOR_NAVY_HEADER);

        DefaultTableCellRenderer centerRenderer = new DefaultTableCellRenderer();
        centerRenderer.setHorizontalAlignment(SwingConstants.CENTER);
        liveScoreboardTable.getColumnModel().getColumn(0).setMaxWidth(55);
        liveScoreboardTable.getColumnModel().getColumn(0).setCellRenderer(centerRenderer);
        liveScoreboardTable.getColumnModel().getColumn(2).setCellRenderer(centerRenderer);
        liveScoreboardTable.getColumnModel().getColumn(3).setCellRenderer(centerRenderer);

        scoreboardCard.add(sbHeader, BorderLayout.NORTH);
        scoreboardCard.add(new JScrollPane(liveScoreboardTable), BorderLayout.CENTER);

        // Bottom: Locked Words Live Stream (DefaultListModel / JList)
        JPanel lockedCard = new JPanel(new BorderLayout(0, 8));
        lockedCard.setBackground(MainClientApp.COLOR_CARD);
        lockedCard.setBorder(new CompoundBorder(
                new LineBorder(MainClientApp.COLOR_BORDER, 1, true),
                new EmptyBorder(12, 14, 12, 14)
        ));

        JPanel lwHeader = new JPanel(new BorderLayout());
        lwHeader.setBackground(MainClientApp.COLOR_NAVY_HEADER);
        lwHeader.setBorder(new EmptyBorder(8, 12, 8, 12));
        JLabel lwTitle = new JLabel("[*] Claimed / Locked Words Feed");
        lwTitle.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 14));
        lwTitle.setForeground(Color.WHITE);
        lwHeader.add(lwTitle, BorderLayout.WEST);

        lockedWordsListModel = new DefaultListModel<>();
        lockedWordsList = new JList<>(lockedWordsListModel);
        lockedWordsList.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 13));
        lockedWordsList.setBackground(new Color(248, 250, 252));
        lockedWordsList.setForeground(MainClientApp.COLOR_TEXT_DARK);
        lockedWordsList.setFixedCellHeight(26);

        lockedCard.add(lwHeader, BorderLayout.NORTH);
        lockedCard.add(new JScrollPane(lockedWordsList), BorderLayout.CENTER);

        rightContainer.add(scoreboardCard);
        rightContainer.add(lockedCard);
        return rightContainer;
    }

    // =========================================================================
    // Match Lifecycle & Event Callbacks
    // =========================================================================

    /**
     * Resets the arena state and populates the 12 letter tiles when {@code MATCH_STARTED} arrives.
     */
    public void startNewMatch(List<Character> boardLetters, int durationSeconds) {
        Runnable resetTask = () -> {
            this.matchDurationSeconds = durationSeconds > 0 ? durationSeconds : 120;
            this.controlsLocked = false;

            // Reset Timer
            timerProgressBar.setMaximum(this.matchDurationSeconds);
            timerProgressBar.setValue(this.matchDurationSeconds);
            timerProgressBar.setForeground(MainClientApp.COLOR_PRIMARY);
            timerProgressBar.setString(this.matchDurationSeconds + "s remaining");

            hintDisplayLabel.setText("[Hint]: Available (1x)");
            updateStatusBanner("[*] Match started! Claim words before your opponents!", Color.WHITE);
            clearIncomingTradeOffers();

            this.latestLeaderboard = Collections.emptyList();
            liveScoreboardModel.setRowCount(0);
            lockedWordsListModel.clear();
            wordInputField.setText("");
            wordInputField.setEnabled(true);
            submitWordButton.setEnabled(true);
            clearWordButton.setEnabled(true);

            // Reset Bonus Letter Slot & Unlimited Shuffle
            this.grantedFreeLetter = null;
            bonusLetterButton.setText("Bonus: [ - ]");
            bonusLetterButton.setBackground(new Color(71, 85, 105));
            bonusLetterButton.setEnabled(false);

            shuffleBoardButton.setEnabled(true);
            shuffleBoardButton.setText("[Shuffle Board]");

            // Reset 4-choose-3 Power-Up State
            this.maxPowerUpsPerMatch = ConfigManager.getInstance().getMaxPowerUpsPerMatch() > 0
                    ? ConfigManager.getInstance().getMaxPowerUpsPerMatch() : 3;
            this.powerUpsUsedCount = 0;
            this.hintUsed = false;
            this.doubleScoreUsed = false;
            this.extraTimeUsed = false;
            this.freeLetterUsed = false;

            powerUpsCountLabel.setText("Power-Ups Used: 0 / " + maxPowerUpsPerMatch);
            powerUpsCountLabel.setForeground(MainClientApp.COLOR_PRIMARY);

            hintButton.setEnabled(true);
            hintButton.setText("[Hint] (RMI)");

            doubleScoreButton.setEnabled(true);
            doubleScoreButton.setText("[2x Score]");

            extraTimeButton.setEnabled(true);
            extraTimeButton.setText("[+30s Time]");

            freeLetterButton.setEnabled(true);
            freeLetterButton.setText("[Free Letter]");

            // Reset Letter Trading State
            stopPendingTradeCountdown();
            this.tradeCompleted = false;
            this.myPendingOfferId = null;
            populateTradeLetterCombo(boardLetters);
            tradeLetterCombo.setEnabled(tradeLetterCombo.getItemCount() > 0);
            tradePointsSpinner.setEnabled(true);
            sendTradeButton.setEnabled(tradeLetterCombo.getItemCount() > 0);
            sendTradeButton.setText("[Send Trade Offer (1x)]");

            // Render symmetric 2x6 board with clean tile state (extraCount=0, crossedOut=false)
            renderFreshBoardTiles(boardLetters);
            wordInputField.requestFocusInWindow();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            resetTask.run();
        } else {
            SwingUtilities.invokeLater(resetTask);
        }
    }

    private void populateTradeLetterCombo(List<Character> boardLetters) {
        tradeLetterCombo.removeAllItems();
        if (boardLetters == null) {
            return;
        }
        Set<Character> uniqueLetters = new TreeSet<>();
        for (Character c : boardLetters) {
            if (c != null && Character.isLetter(c)) {
                uniqueLetters.add(Character.toUpperCase(c));
            }
        }
        for (Character c : uniqueLetters) {
            tradeLetterCombo.addItem(c);
        }
    }

    /**
     * Immediately disables word submission inputs, power-up controls, and trading controls
     * when the player's personal time expires or the match ends.
     */
    public void disableMatchControls() {
        Runnable disableTask = () -> {
            controlsLocked = true;
            wordInputField.setEnabled(false);
            submitWordButton.setEnabled(false);
            clearWordButton.setEnabled(false);
            hintButton.setEnabled(false);
            doubleScoreButton.setEnabled(false);
            extraTimeButton.setEnabled(false);
            freeLetterButton.setEnabled(false);
            shuffleBoardButton.setEnabled(false);
            bonusLetterButton.setEnabled(false);
            tradeLetterCombo.setEnabled(false);
            tradePointsSpinner.setEnabled(false);
            sendTradeButton.setEnabled(false);
            stopPendingTradeCountdown();
            clearIncomingTradeOffers();
        };
        if (SwingUtilities.isEventDispatchThread()) {
            disableTask.run();
        } else {
            SwingUtilities.invokeLater(disableTask);
        }
    }

    /**
     * Re-enables active match controls (e.g., if +30s Extra Time arrives right after the local timer
     * briefly hit 0s in a race condition) while respecting already-used power-ups and trade limits.
     */
    private void enableActiveMatchControls() {
        controlsLocked = false;
        wordInputField.setEnabled(true);
        submitWordButton.setEnabled(true);
        clearWordButton.setEnabled(true);
        shuffleBoardButton.setEnabled(true);
        bonusLetterButton.setEnabled(grantedFreeLetter != null);

        if (powerUpsUsedCount < maxPowerUpsPerMatch) {
            if (!hintUsed) {
                hintButton.setEnabled(true);
                hintButton.setText("[Hint] (RMI)");
            }
            if (!doubleScoreUsed) {
                doubleScoreButton.setEnabled(true);
                doubleScoreButton.setText("[2x Score]");
            }
            if (!extraTimeUsed) {
                extraTimeButton.setEnabled(true);
                extraTimeButton.setText("[+30s Time]");
            }
            if (!freeLetterUsed) {
                freeLetterButton.setEnabled(true);
                freeLetterButton.setText("[Free Letter]");
            }
        }
        refreshPowerUpBudgetUI();

        if (!tradeCompleted && myPendingOfferId == null && tradeLetterCombo.getItemCount() > 0) {
            tradeLetterCombo.setEnabled(true);
            tradePointsSpinner.setEnabled(true);
            sendTradeButton.setEnabled(true);
            sendTradeButton.setText("[Send Trade Offer (1x)]");
        }
        wordInputField.requestFocusInWindow();
    }

    private void renderFreshBoardTiles(List<Character> letters) {
        for (int i = 0; i < tileButtons.size(); i++) {
            LetterTileButton tile = tileButtons.get(i);
            if (letters != null && i < letters.size() && letters.get(i) != null) {
                char ch = Character.toUpperCase(letters.get(i));
                int pts = dictionaryManager.getLetterScore(ch);
                tile.resetState(ch, pts);
            } else {
                tile.resetState('?', 0);
            }
        }
    }

    /**
     * Backwards-compatible single-timer tick update.
     */
    public void updateTimerTick(int remainingSeconds) {
        updatePlayerTimerTick(remainingSeconds, remainingSeconds);
    }

    /**
     * Updates the countdown bar on every {@code TIMER_TICK|myRemaining|maxMatchRemaining}.
     * Supports personal +30s overtime and waiting-for-overtime UI when personal time reaches 0.
     */
    public void updatePlayerTimerTick(int myRemainingSeconds, int maxMatchRemainingSeconds) {
        SwingUtilities.invokeLater(() -> {
            int myClamped = Math.max(0, myRemainingSeconds);
            int maxClamped = Math.max(0, maxMatchRemainingSeconds);

            if (myClamped > timerProgressBar.getMaximum()) {
                timerProgressBar.setMaximum(myClamped);
            }

            if (myClamped > 0) {
                timerProgressBar.setValue(myClamped);
                timerProgressBar.setString(myClamped + "s remaining");
                if (myClamped <= 15) {
                    timerProgressBar.setForeground(MainClientApp.COLOR_DANGER);
                } else {
                    timerProgressBar.setForeground(MainClientApp.COLOR_PRIMARY);
                }
            } else if (maxClamped > 0) {
                if (!controlsLocked) {
                    disableMatchControls();
                }
                timerProgressBar.setValue(0);
                timerProgressBar.setForeground(COLOR_HINT);
                timerProgressBar.setString("0s — Waiting for Extra Time (" + maxClamped + "s)...");
                updateStatusBanner(
                        "[*] Your time is up! Waiting for opponents in Extra Time (" + maxClamped + "s remaining)...",
                        new Color(253, 224, 71)
                );
            } else {
                if (!controlsLocked) {
                    disableMatchControls();
                }
                timerProgressBar.setValue(0);
                timerProgressBar.setForeground(MainClientApp.COLOR_DANGER);
                timerProgressBar.setString("0s — Match Ended");
            }
        });
    }

    /**
     * Called when {@code WORD_LOCKED|username|word|pointsEarned} is broadcast by the server.
     */
    public void onWordLocked(String username, String word, int pointsEarned) {
        SwingUtilities.invokeLater(() -> {
            String entry = String.format("[*] %s  —  %s (+%d pts)", username, word, pointsEarned);
            lockedWordsListModel.add(0, entry);

            String bannerMsg = String.format("[*] %s claimed '%s' (+%d pts)!", username, word, pointsEarned);
            if (username != null && username.equalsIgnoreCase(mainApp.getCurrentUsername())) {
                updateStatusBanner(bannerMsg, new Color(134, 239, 172));
                if ("2x ACTIVE!".equals(doubleScoreButton.getText()) || "[2x ACTIVE!]".equals(doubleScoreButton.getText())) {
                    doubleScoreButton.setText("[2x Used]");
                }
            } else {
                updateStatusBanner(bannerMsg, new Color(253, 224, 71));
            }
        });
    }

    /**
     * Called when {@code WORD_REJECTED|word|reason} is sent to this player.
     */
    public void onWordRejected(String word, String reason) {
        SwingUtilities.invokeLater(() -> {
            String msg = "[!] " + (reason != null && !reason.isBlank() ? reason : ("Word '" + word + "' rejected!"));
            updateStatusBanner(msg, new Color(252, 165, 165));
        });
    }

    /**
     * Called when {@code SCOREBOARD_UPDATE} arrives from the server.
     */
    public void updateScoreboard(List<PlayerScore> leaderboard) {
        SwingUtilities.invokeLater(() -> {
            this.latestLeaderboard = leaderboard != null ? new ArrayList<>(leaderboard) : Collections.emptyList();
            liveScoreboardModel.setRowCount(0);
            int rank = 1;
            for (PlayerScore ps : this.latestLeaderboard) {
                liveScoreboardModel.addRow(new Object[]{
                        "#" + rank++,
                        ps.getUsername(),
                        ps.getScore() + " pts",
                        ps.getWordsFoundCount()
                });
            }
        });
    }

    /**
     * Called when {@code 2X_ACTIVATED|username|success} arrives.
     */
    public void onDoubleScoreActivated(String username, boolean success) {
        SwingUtilities.invokeLater(() -> {
            if (username != null && username.equalsIgnoreCase(mainApp.getCurrentUsername())) {
                if (success) {
                    doubleScoreUsed = true;
                    doubleScoreButton.setEnabled(false);
                    doubleScoreButton.setText("2x ACTIVE!");
                    refreshPowerUpBudgetUI();
                    updateStatusBanner("[*] 2x Score Power-Up Activated! Your next valid word earns DOUBLE points!", new Color(253, 186, 116));
                } else {
                    if (!doubleScoreUsed && !controlsLocked && powerUpsUsedCount < maxPowerUpsPerMatch) {
                        doubleScoreButton.setEnabled(true);
                        doubleScoreButton.setText("[2x Score]");
                    } else {
                        doubleScoreButton.setEnabled(false);
                        doubleScoreButton.setText(doubleScoreUsed ? "[2x Used]" : "Limit (" + maxPowerUpsPerMatch + "/" + maxPowerUpsPerMatch + ")");
                    }
                    updateStatusBanner("[!] 2x Score Power-Up unavailable (already used or power-up limit reached).", new Color(252, 165, 165));
                }
            }
        });
    }

    /**
     * Called when {@code EXTRA_TIME_ACTIVATED|username|addedSeconds|newRemainingSeconds} arrives.
     */
    public void onExtraTimeActivated(String username, int addedSeconds, int newRemainingSeconds) {
        SwingUtilities.invokeLater(() -> {
            if (username != null && username.equalsIgnoreCase(mainApp.getCurrentUsername())) {
                extraTimeUsed = true;
                extraTimeButton.setEnabled(false);
                extraTimeButton.setText("[+30s Used]");
                refreshPowerUpBudgetUI();

                if (newRemainingSeconds > 0 && controlsLocked) {
                    enableActiveMatchControls();
                }

                if (newRemainingSeconds > timerProgressBar.getMaximum()) {
                    timerProgressBar.setMaximum(newRemainingSeconds);
                }
                timerProgressBar.setValue(Math.max(0, newRemainingSeconds));
                timerProgressBar.setForeground(MainClientApp.COLOR_PRIMARY);
                timerProgressBar.setString(newRemainingSeconds + "s remaining (+" + addedSeconds + "s!)");
                updateStatusBanner(
                        "[*] Personal Extra Time activated! +" + addedSeconds + "s added (Now " + newRemainingSeconds + "s remaining).",
                        new Color(191, 219, 254)
                );
            } else {
                updateStatusBanner(
                        "[*] " + username + " activated +" + addedSeconds + "s Personal Extra Time!",
                        new Color(253, 224, 71)
                );
            }
        });
    }

    /**
     * Called when {@code FREE_LETTER_GRANTED|username|letter} arrives.
     */
    public void onFreeLetterGranted(String username, char letter) {
        SwingUtilities.invokeLater(() -> {
            if (username != null && username.equalsIgnoreCase(mainApp.getCurrentUsername()) && Character.isLetter(letter)) {
                char upper = Character.toUpperCase(letter);
                int pts = dictionaryManager.getLetterScore(upper);

                freeLetterUsed = true;
                grantedFreeLetter = upper;

                freeLetterButton.setEnabled(false);
                freeLetterButton.setText("[Free: " + upper + "]");

                bonusLetterButton.setText("Bonus: [ " + upper + " (" + pts + "p) ]");
                bonusLetterButton.setBackground(COLOR_FREE_LETTER);
                bonusLetterButton.setEnabled(!controlsLocked);
                bonusLetterButton.setToolTipText("Click to append bonus letter '" + upper + "' (" + pts + " pts) to your word");

                refreshPowerUpBudgetUI();
                updateStatusBanner(
                        "[*] Free Letter granted: '" + upper + "' (" + pts + "p)! Click the Bonus slot or type it directly!",
                        new Color(153, 246, 228)
                );
            }
        });
    }

    /**
     * Called when {@code TRADE_OFFER_RECEIVED|offerId|buyer|letter|points|timeoutSeconds} arrives.
     * Enqueues opponent offers in a FIFO queue so concurrent offers from multiple opponents never overwrite each other.
     */
    public void onTradeOfferReceived(String offerId, String buyer, char letter, int points, int timeoutSeconds) {
        SwingUtilities.invokeLater(() -> {
            char upper = Character.toUpperCase(letter);
            String me = mainApp.getCurrentUsername();
            if (buyer != null && buyer.equalsIgnoreCase(me)) {
                myPendingOfferId = offerId;
                startPendingTradeCountdown(timeoutSeconds > 0 ? timeoutSeconds : 15);
                updateStatusBanner(
                        "[TRADE] Your offer for '" + upper + "' (+" + points + " pts) was sent to opponents (" + timeoutSeconds + "s)...",
                        new Color(216, 180, 254)
                );
            } else if (!controlsLocked && offerId != null && !offerId.isBlank()) {
                enqueueIncomingTradeOffer(new IncomingTradeOffer(offerId, buyer, upper, points));
            }
        });
    }

    /**
     * Called when {@code TRADE_COMPLETED|offerId|buyer|seller|letter|points} arrives.
     */
    public void onTradeCompleted(String offerId, String buyer, String seller, char letter, int points) {
        SwingUtilities.invokeLater(() -> {
            char upper = Character.toUpperCase(letter);
            removeIncomingTradeOffer(offerId);

            String me = mainApp.getCurrentUsername();
            if (buyer != null && buyer.equalsIgnoreCase(me)) {
                stopPendingTradeCountdown();
                myPendingOfferId = null;
                tradeCompleted = true;
                tradeLetterCombo.setEnabled(false);
                tradePointsSpinner.setEnabled(false);
                sendTradeButton.setEnabled(false);
                sendTradeButton.setText("Trade Used (1/1)");

                applyBoughtLetter(upper);
                updateStatusBanner(
                        "[TRADE] " + seller + " accepted! You gained an extra '" + upper + "' (+1 badge) — 0 points deducted!",
                        new Color(134, 239, 172)
                );
            } else if (seller != null && seller.equalsIgnoreCase(me)) {
                applySoldLetter(upper);
                updateStatusBanner(
                        "[TRADE] You sold '" + upper + "' to " + buyer + " and earned +" + points + " bonus points!",
                        new Color(134, 239, 172)
                );
            } else {
                updateStatusBanner(
                        "[TRADE] " + seller + " traded '" + upper + "' to " + buyer + " for +" + points + " pts.",
                        new Color(253, 224, 71)
                );
            }
        });
    }

    /**
     * Called when {@code TRADE_EXPIRED|offerId|buyer|letter|reason} arrives.
     */
    public void onTradeExpired(String offerId, String buyer, char letter, String reason) {
        SwingUtilities.invokeLater(() -> {
            char upper = Character.toUpperCase(letter);
            removeIncomingTradeOffer(offerId);

            String me = mainApp.getCurrentUsername();
            if (buyer != null && buyer.equalsIgnoreCase(me)) {
                stopPendingTradeCountdown();
                myPendingOfferId = null;
                if (!controlsLocked && !tradeCompleted) {
                    tradeLetterCombo.setEnabled(tradeLetterCombo.getItemCount() > 0);
                    tradePointsSpinner.setEnabled(true);
                    sendTradeButton.setEnabled(tradeLetterCombo.getItemCount() > 0);
                    sendTradeButton.setText("[Send Trade Offer (1x)]");
                }
                updateStatusBanner(
                        "[TRADE] Offer for '" + upper + "' ended (" + reason + "). Your trade right is still available!",
                        new Color(253, 224, 71)
                );
            }
        });
    }

    /**
     * Called when {@code TRADE_REJECTED|reason} arrives.
     */
    public void onTradeRejected(String reason) {
        SwingUtilities.invokeLater(() -> {
            if (myPendingOfferId == null && !tradeCompleted && !controlsLocked) {
                stopPendingTradeCountdown();
                tradeLetterCombo.setEnabled(tradeLetterCombo.getItemCount() > 0);
                tradePointsSpinner.setEnabled(true);
                sendTradeButton.setEnabled(tradeLetterCombo.getItemCount() > 0);
                sendTradeButton.setText("[Send Trade Offer (1x)]");
            }
            updateStatusBanner("[TRADE] " + (reason != null ? reason : "Trade request rejected."), new Color(252, 165, 165));
        });
    }

    /**
     * Non-blocking error handler for server errors received while the player is inside the Arena.
     */
    public void onServerErrorInArena(String reason) {
        SwingUtilities.invokeLater(() -> {
            // Restore any requesting power-up button if it wasn't actually consumed
            if (!controlsLocked && powerUpsUsedCount < maxPowerUpsPerMatch) {
                if (!extraTimeUsed && "+30s Requesting...".equals(extraTimeButton.getText())) {
                    extraTimeButton.setEnabled(true);
                    extraTimeButton.setText("[+30s Time]");
                }
                if (!freeLetterUsed && "[Free...]".equals(freeLetterButton.getText())) {
                    freeLetterButton.setEnabled(true);
                    freeLetterButton.setText("[Free Letter]");
                }
                if (!doubleScoreUsed && "2x Requesting...".equals(doubleScoreButton.getText())) {
                    doubleScoreButton.setEnabled(true);
                    doubleScoreButton.setText("[2x Score]");
                }
            }
            updateStatusBanner("[!] " + (reason != null ? reason : "Action unavailable."), new Color(252, 165, 165));
        });
    }

    // =========================================================================
    // 2x6 Tile Mutation Helpers (Buyer +1 Badge / Seller Cross-Out)
    // =========================================================================

    private void applyBoughtLetter(char letter) {
        // First restore a crossed-out tile of the same letter if one exists
        for (LetterTileButton tile : tileButtons) {
            if (tile.getLetter() == letter && tile.isCrossedOut()) {
                tile.setCrossedOut(false);
                return;
            }
        }
        // Otherwise increment the +1 badge on the first matching tile
        for (LetterTileButton tile : tileButtons) {
            if (tile.getLetter() == letter) {
                tile.incrementExtraCount();
                return;
            }
        }
    }

    private void applySoldLetter(char letter) {
        // First decrement an existing +1 badge if present
        for (LetterTileButton tile : tileButtons) {
            if (tile.getLetter() == letter && tile.getExtraCount() > 0) {
                tile.decrementExtraCount();
                return;
            }
        }
        // Otherwise cross out an available tile of that letter
        for (LetterTileButton tile : tileButtons) {
            if (tile.getLetter() == letter && !tile.isCrossedOut()) {
                tile.setCrossedOut(true);
                return;
            }
        }
    }

    // =========================================================================
    // Power-Up Budget Enforcement (4-choose-3)
    // =========================================================================

    private void refreshPowerUpBudgetUI() {
        powerUpsUsedCount = (hintUsed ? 1 : 0)
                + (doubleScoreUsed ? 1 : 0)
                + (extraTimeUsed ? 1 : 0)
                + (freeLetterUsed ? 1 : 0);

        powerUpsCountLabel.setText("Power-Ups Used: " + powerUpsUsedCount + " / " + maxPowerUpsPerMatch);
        if (powerUpsUsedCount >= maxPowerUpsPerMatch) {
            powerUpsCountLabel.setForeground(MainClientApp.COLOR_DANGER);
            String limitLabel = "Limit (" + maxPowerUpsPerMatch + "/" + maxPowerUpsPerMatch + ")";
            if (!hintUsed) {
                hintButton.setEnabled(false);
                hintButton.setText(limitLabel);
            }
            if (!doubleScoreUsed) {
                doubleScoreButton.setEnabled(false);
                doubleScoreButton.setText(limitLabel);
            }
            if (!extraTimeUsed) {
                extraTimeButton.setEnabled(false);
                extraTimeButton.setText(limitLabel);
            }
            if (!freeLetterUsed) {
                freeLetterButton.setEnabled(false);
                freeLetterButton.setText(limitLabel);
            }
        } else {
            powerUpsCountLabel.setForeground(MainClientApp.COLOR_PRIMARY);
        }
    }

    // =========================================================================
    // Player Actions (Word Submit, Unlimited Shuffle, 4 Power-Ups, Letter Trade)
    // =========================================================================

    private void submitCurrentWord() {
        if (!wordInputField.isEnabled()) {
            return;
        }
        String rawWord = wordInputField.getText().trim().toUpperCase(Locale.ENGLISH);
        if (rawWord.isEmpty()) {
            return;
        }
        wordInputField.setText("");
        wordInputField.requestFocusInWindow();

        if (mainApp.getGameClient() != null && mainApp.getGameClient().isConnected()) {
            mainApp.getGameClient().submitWord(mainApp.getCurrentUsername(), rawWord);
        }
    }

    /**
     * Unlimited board shuffle: rearranges the 12 tile slots while preserving each tile's
     * letter, points, {@code extraCount} (+1 badge), and {@code crossedOut} state.
     */
    private void triggerUnlimitedBoardShuffle() {
        if (controlsLocked) {
            return;
        }
        List<TileSnapshot> snapshots = new ArrayList<>(tileButtons.size());
        for (LetterTileButton tile : tileButtons) {
            snapshots.add(new TileSnapshot(tile.getLetter(), tile.getPoints(), tile.getExtraCount(), tile.isCrossedOut()));
        }
        Collections.shuffle(snapshots);
        for (int i = 0; i < tileButtons.size(); i++) {
            TileSnapshot snap = snapshots.get(i);
            tileButtons.get(i).applySnapshot(snap.letter, snap.points, snap.extraCount, snap.crossedOut);
        }
        updateStatusBanner("[*] Board tiles shuffled!", new Color(191, 219, 254));
        wordInputField.requestFocusInWindow();
    }

    private void triggerHintPowerUp() {
        if (controlsLocked || hintUsed || powerUpsUsedCount >= maxPowerUpsPerMatch) {
            return;
        }
        hintButton.setEnabled(false);
        hintButton.setText("[Hint] Loading...");

        final String username = mainApp.getCurrentUsername();
        SwingWorker<String, Void> worker = new SwingWorker<>() {
            private String errorMsg = null;

            @Override
            protected String doInBackground() {
                try {
                    return mainApp.getRmiClientHelper().requestHint(username);
                } catch (Exception e) {
                    errorMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    return null;
                }
            }

            @Override
            protected void done() {
                try {
                    String hint = get();
                    if (hint != null && !hint.isBlank()) {
                        hintUsed = true;
                        hintButton.setEnabled(false);
                        hintButton.setText("[Hint] Used");
                        hintDisplayLabel.setText("[Hint]: " + hint);
                        refreshPowerUpBudgetUI();
                        updateStatusBanner("[*] RMI Hint received:  " + hint, new Color(253, 224, 71));
                    } else if (errorMsg != null) {
                        if (!controlsLocked && powerUpsUsedCount < maxPowerUpsPerMatch) {
                            hintButton.setEnabled(true);
                            hintButton.setText("[Hint] (RMI)");
                        }
                        updateStatusBanner("[!] Hint RMI Error: " + errorMsg, new Color(252, 165, 165));
                    } else {
                        if (!controlsLocked && !hintUsed && powerUpsUsedCount < maxPowerUpsPerMatch) {
                            hintButton.setEnabled(true);
                            hintButton.setText("[Hint] (RMI)");
                        } else {
                            hintButton.setEnabled(false);
                            hintButton.setText(hintUsed ? "[Hint] Used" : "Limit (" + maxPowerUpsPerMatch + "/" + maxPowerUpsPerMatch + ")");
                        }
                        hintDisplayLabel.setText("[Hint]: None available");
                        updateStatusBanner("[!] No unclaimed hint words available or power-up limit reached.", new Color(253, 224, 71));
                    }
                } catch (Exception ex) {
                    if (!controlsLocked && !hintUsed && powerUpsUsedCount < maxPowerUpsPerMatch) {
                        hintButton.setEnabled(true);
                        hintButton.setText("[Hint] (RMI)");
                    }
                }
                wordInputField.requestFocusInWindow();
            }
        };
        worker.execute();
    }

    private void triggerDoubleScorePowerUp() {
        if (controlsLocked || doubleScoreUsed || powerUpsUsedCount >= maxPowerUpsPerMatch) {
            return;
        }
        if (mainApp.getGameClient() == null || !mainApp.getGameClient().isConnected()) {
            updateStatusBanner("[!] Not connected to server.", new Color(252, 165, 165));
            return;
        }
        doubleScoreButton.setEnabled(false);
        doubleScoreButton.setText("2x Requesting...");
        mainApp.getGameClient().activateDoubleScore(mainApp.getCurrentUsername());
        wordInputField.requestFocusInWindow();
    }

    private void triggerExtraTimePowerUp() {
        if (controlsLocked || extraTimeUsed || powerUpsUsedCount >= maxPowerUpsPerMatch) {
            return;
        }
        if (mainApp.getGameClient() == null || !mainApp.getGameClient().isConnected()) {
            updateStatusBanner("[!] Not connected to server.", new Color(252, 165, 165));
            return;
        }
        extraTimeButton.setEnabled(false);
        extraTimeButton.setText("+30s Requesting...");
        mainApp.getGameClient().activateExtraTime(mainApp.getCurrentUsername());
        wordInputField.requestFocusInWindow();
    }

    private void triggerFreeLetterPowerUp() {
        if (controlsLocked || freeLetterUsed || powerUpsUsedCount >= maxPowerUpsPerMatch) {
            return;
        }
        if (mainApp.getGameClient() == null || !mainApp.getGameClient().isConnected()) {
            updateStatusBanner("[!] Not connected to server.", new Color(252, 165, 165));
            return;
        }
        freeLetterButton.setEnabled(false);
        freeLetterButton.setText("[Free...]");
        mainApp.getGameClient().useFreeLetter(mainApp.getCurrentUsername());
        wordInputField.requestFocusInWindow();
    }

    private void triggerSendTradeOffer() {
        if (controlsLocked || tradeCompleted || myPendingOfferId != null) {
            return;
        }
        if (mainApp.getGameClient() == null || !mainApp.getGameClient().isConnected()) {
            updateStatusBanner("[!] Not connected to server.", new Color(252, 165, 165));
            return;
        }
        Character selectedLetter = (Character) tradeLetterCombo.getSelectedItem();
        if (selectedLetter == null) {
            return;
        }
        int offeredPoints = ((Number) tradePointsSpinner.getValue()).intValue();
        int timeoutSec = ConfigManager.getInstance().getTradeOfferTimeoutSeconds();
        if (timeoutSec <= 0) {
            timeoutSec = 15;
        }

        tradeLetterCombo.setEnabled(false);
        tradePointsSpinner.setEnabled(false);
        sendTradeButton.setEnabled(false);
        sendTradeButton.setText("Pending (" + timeoutSec + "s)...");

        mainApp.getGameClient().sendTradeOffer(mainApp.getCurrentUsername(), selectedLetter, offeredPoints);
        wordInputField.requestFocusInWindow();
    }

    private void acceptCurrentIncomingTrade() {
        IncomingTradeOffer offer = currentIncomingOffer;
        currentIncomingOffer = null;
        showNextIncomingTradeOffer();
        if (offer != null && !controlsLocked && mainApp.getGameClient() != null && mainApp.getGameClient().isConnected()) {
            mainApp.getGameClient().acceptTradeOffer(mainApp.getCurrentUsername(), offer.offerId);
        }
        wordInputField.requestFocusInWindow();
    }

    private void ignoreCurrentIncomingTrade() {
        IncomingTradeOffer offer = currentIncomingOffer;
        currentIncomingOffer = null;
        showNextIncomingTradeOffer();
        if (offer != null && !controlsLocked && mainApp.getGameClient() != null && mainApp.getGameClient().isConnected()) {
            mainApp.getGameClient().ignoreTradeOffer(mainApp.getCurrentUsername(), offer.offerId);
        }
        wordInputField.requestFocusInWindow();
    }

    private void enqueueIncomingTradeOffer(IncomingTradeOffer offer) {
        if (currentIncomingOffer != null && currentIncomingOffer.offerId.equals(offer.offerId)) {
            return;
        }
        for (IncomingTradeOffer queued : incomingTradeQueue) {
            if (queued.offerId.equals(offer.offerId)) {
                return;
            }
        }
        if (currentIncomingOffer == null) {
            displayIncomingTradeOffer(offer);
        } else {
            incomingTradeQueue.offerLast(offer);
            refreshIncomingTradeBannerText();
        }
    }

    private void removeIncomingTradeOffer(String offerId) {
        if (offerId == null || offerId.isBlank()) {
            return;
        }
        incomingTradeQueue.removeIf(o -> offerId.equals(o.offerId));
        if (currentIncomingOffer != null && offerId.equals(currentIncomingOffer.offerId)) {
            currentIncomingOffer = null;
            showNextIncomingTradeOffer();
        } else if (currentIncomingOffer != null) {
            refreshIncomingTradeBannerText();
        }
    }

    private void showNextIncomingTradeOffer() {
        IncomingTradeOffer next = incomingTradeQueue.pollFirst();
        if (next != null && !controlsLocked) {
            displayIncomingTradeOffer(next);
        } else {
            currentIncomingOffer = null;
            if (incomingTradeBanner != null && incomingTradeBanner.isVisible()) {
                incomingTradeBanner.setVisible(false);
                topCard.revalidate();
                topCard.repaint();
            }
        }
    }

    private void displayIncomingTradeOffer(IncomingTradeOffer offer) {
        currentIncomingOffer = offer;
        refreshIncomingTradeBannerText();
        acceptTradeButton.setText("Accept (+" + offer.points + "p)");
        acceptTradeButton.setEnabled(true);
        ignoreTradeButton.setEnabled(true);
        incomingTradeBanner.setVisible(true);
        topCard.revalidate();
        topCard.repaint();
    }

    private void refreshIncomingTradeBannerText() {
        if (currentIncomingOffer == null) {
            return;
        }
        String suffix = incomingTradeQueue.isEmpty() ? "" : " (+" + incomingTradeQueue.size() + " more)";
        incomingTradeLabel.setText("[TRADE] " + currentIncomingOffer.buyer + " offers +" + currentIncomingOffer.points
                + " pts for your '" + currentIncomingOffer.letter + "'!" + suffix);
    }

    private void clearIncomingTradeOffers() {
        incomingTradeQueue.clear();
        currentIncomingOffer = null;
        if (incomingTradeBanner != null && incomingTradeBanner.isVisible()) {
            incomingTradeBanner.setVisible(false);
            topCard.revalidate();
            topCard.repaint();
        }
    }

    private void startPendingTradeCountdown(int timeoutSeconds) {
        stopPendingTradeCountdown();
        pendingTradeSecondsLeft = timeoutSeconds;
        sendTradeButton.setEnabled(false);
        sendTradeButton.setText("Pending (" + pendingTradeSecondsLeft + "s)...");
        pendingTradeCountdownTimer = new javax.swing.Timer(1000, e -> {
            pendingTradeSecondsLeft--;
            if (pendingTradeSecondsLeft > 0) {
                sendTradeButton.setText("Pending (" + pendingTradeSecondsLeft + "s)...");
            } else {
                stopPendingTradeCountdown();
            }
        });
        pendingTradeCountdownTimer.start();
    }

    private void stopPendingTradeCountdown() {
        if (pendingTradeCountdownTimer != null) {
            pendingTradeCountdownTimer.stop();
            pendingTradeCountdownTimer = null;
        }
    }

    private void updateStatusBanner(String message, Color textColor) {
        statusBannerLabel.setText(message);
        statusBannerLabel.setForeground(textColor);
    }

    public List<PlayerScore> getLatestLeaderboard() {
        return latestLeaderboard;
    }

    // =========================================================================
    // Custom 12-Letter Board Tile Component (with +1 Badge & Crossed-Out State)
    // =========================================================================

    private static final class IncomingTradeOffer {
        final String offerId;
        final String buyer;
        final char letter;
        final int points;

        IncomingTradeOffer(String offerId, String buyer, char letter, int points) {
            this.offerId = offerId;
            this.buyer = buyer;
            this.letter = letter;
            this.points = points;
        }
    }

    private static final class TileSnapshot {
        final char letter;
        final int points;
        final int extraCount;
        final boolean crossedOut;

        TileSnapshot(char letter, int points, int extraCount, boolean crossedOut) {
            this.letter = letter;
            this.points = points;
            this.extraCount = extraCount;
            this.crossedOut = crossedOut;
        }
    }

    /**
     * Custom Swing button representing one of the 12 board letter tiles in the symmetric 2x6 grid.
     * Supports:
     * <ul>
     *     <li>{@code extraCount}: renders an emerald-green {@code +1} (or {@code +2}) badge in the top-left corner when bought in a trade.</li>
     *     <li>{@code crossedOut}: renders a muted gray tile with a diagonal cross-out line and disables clicking when sold in a trade.</li>
     * </ul>
     */
    private static class LetterTileButton extends JButton {
        private char letter;
        private int points;
        private int extraCount;
        private boolean crossedOut;

        public LetterTileButton(char letter, int points) {
            this.letter = letter;
            this.points = points;
            this.extraCount = 0;
            this.crossedOut = false;
            setFocusPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setPreferredSize(new Dimension(84, 84));
        }

        public void resetState(char letter, int points) {
            this.letter = letter;
            this.points = points;
            this.extraCount = 0;
            this.crossedOut = false;
            setEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            repaint();
        }

        public void applySnapshot(char letter, int points, int extraCount, boolean crossedOut) {
            this.letter = letter;
            this.points = points;
            this.extraCount = Math.max(0, extraCount);
            this.crossedOut = crossedOut;
            setEnabled(!crossedOut);
            setCursor(crossedOut ? Cursor.getDefaultCursor() : Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            repaint();
        }

        public char getLetter() {
            return letter;
        }

        public int getPoints() {
            return points;
        }

        public int getExtraCount() {
            return extraCount;
        }

        public void incrementExtraCount() {
            this.extraCount++;
            repaint();
        }

        public void decrementExtraCount() {
            if (this.extraCount > 0) {
                this.extraCount--;
                repaint();
            }
        }

        public boolean isCrossedOut() {
            return crossedOut;
        }

        public void setCrossedOut(boolean crossedOut) {
            this.crossedOut = crossedOut;
            setEnabled(!crossedOut);
            setCursor(crossedOut ? Cursor.getDefaultCursor() : Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int w = getWidth();
            int h = getHeight();

            // Tile card background
            if (crossedOut) {
                g2.setColor(new Color(226, 232, 240));
            } else if (getModel().isPressed()) {
                g2.setColor(new Color(219, 234, 254));
            } else if (getModel().isRollover()) {
                g2.setColor(new Color(239, 246, 255));
            } else {
                g2.setColor(new Color(248, 250, 252));
            }
            g2.fillRoundRect(2, 2, w - 4, h - 4, 16, 16);

            // Tile border
            if (crossedOut) {
                g2.setColor(new Color(148, 163, 184));
            } else if (extraCount > 0) {
                g2.setColor(MainClientApp.COLOR_ACCENT_GREEN);
            } else if (getModel().isRollover()) {
                g2.setColor(MainClientApp.COLOR_PRIMARY);
            } else {
                g2.setColor(new Color(203, 213, 225));
            }
            g2.setStroke(new BasicStroke(2f));
            g2.drawRoundRect(2, 2, w - 4, h - 4, 16, 16);

            // Center Big Letter
            String letterStr = String.valueOf(letter);
            g2.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 32));
            g2.setColor(crossedOut ? new Color(148, 163, 184) : MainClientApp.COLOR_NAVY_HEADER);
            FontMetrics fmLetter = g2.getFontMetrics();
            int letterX = (w - fmLetter.stringWidth(letterStr)) / 2;
            int letterY = (h - fmLetter.getHeight()) / 2 + fmLetter.getAscent() - 3;
            g2.drawString(letterStr, letterX, letterY);

            // Bottom-Right Difficulty Score (e.g. "5p")
            String ptsStr = points + "p";
            g2.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 12));
            if (crossedOut) {
                g2.setColor(new Color(148, 163, 184));
            } else if (points >= 5) {
                g2.setColor(new Color(225, 29, 72));
            } else if (points >= 3) {
                g2.setColor(MainClientApp.COLOR_PRIMARY);
            } else {
                g2.setColor(MainClientApp.COLOR_TEXT_MUTED);
            }
            FontMetrics fmPts = g2.getFontMetrics();
            int ptsX = w - fmPts.stringWidth(ptsStr) - 10;
            int ptsY = h - 9;
            g2.drawString(ptsStr, ptsX, ptsY);

            // Top-Left Green "+1" / "+2" Badge for Traded-In Extra Letters
            if (!crossedOut && extraCount > 0) {
                String badgeText = "+" + extraCount;
                g2.setFont(new Font(MainClientApp.FONT_FAMILY, Font.BOLD, 11));
                FontMetrics fmBadge = g2.getFontMetrics();
                int badgeW = Math.max(24, fmBadge.stringWidth(badgeText) + 10);
                int badgeH = 18;
                g2.setColor(MainClientApp.COLOR_ACCENT_GREEN);
                g2.fillRoundRect(7, 7, badgeW, badgeH, 10, 10);
                g2.setColor(Color.WHITE);
                int textX = 7 + (badgeW - fmBadge.stringWidth(badgeText)) / 2;
                int textY = 7 + ((badgeH - fmBadge.getHeight()) / 2) + fmBadge.getAscent();
                g2.drawString(badgeText, textX, textY);
            }

            // Diagonal Cross-Out Line for Sold Letters
            if (crossedOut) {
                g2.setColor(new Color(220, 38, 38, 185));
                g2.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.drawLine(14, 14, w - 14, h - 14);
                g2.drawLine(w - 14, 14, 14, h - 14);
            }

            g2.dispose();
        }
    }
}
