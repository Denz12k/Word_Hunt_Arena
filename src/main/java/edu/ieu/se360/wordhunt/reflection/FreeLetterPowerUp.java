package edu.ieu.se360.wordhunt.reflection;

import edu.ieu.se360.wordhunt.model.PlayerScore;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Free Letter power-up: Grants the player a random English alphabet letter (A-Z)
 * that is not currently present in their personal letter pool.
 */
@PowerUpInfo(
        code = "FREE_LETTER",
        name = "Free Letter",
        description = "Adds a random letter (A-Z) not currently in the player's letter pool.",
        multiplier = 1
)
public class FreeLetterPowerUp implements PowerUp {

    public FreeLetterPowerUp() {
    }

    @Override
    public String activate(PlayerScore playerScore) {
        if (playerScore != null) {
            playerScore.setFreeLetterUsed(true);
        }
        return "FREE_LETTER_ACTIVATED";
    }

    /**
     * Selects a random uppercase English letter (A-Z) that is NOT present in {@code currentLetters}.
     *
     * @param currentLetters the player's current letter pool
     * @return a randomly selected missing letter, or {@code null} if all 26 letters are already present
     */
    public Character pickRandomMissingLetter(Collection<Character> currentLetters) {
        Set<Character> present = new HashSet<>();
        if (currentLetters != null) {
            for (Character ch : currentLetters) {
                if (ch != null) {
                    char upper = Character.toUpperCase(ch);
                    if (upper >= 'A' && upper <= 'Z') {
                        present.add(upper);
                    }
                }
            }
        }

        List<Character> missing = new ArrayList<>(26 - present.size());
        for (char c = 'A'; c <= 'Z'; c++) {
            if (!present.contains(c)) {
                missing.add(c);
            }
        }

        if (missing.isEmpty()) {
            return null;
        }
        int randomIndex = ThreadLocalRandom.current().nextInt(missing.size());
        return missing.get(randomIndex);
    }
}
