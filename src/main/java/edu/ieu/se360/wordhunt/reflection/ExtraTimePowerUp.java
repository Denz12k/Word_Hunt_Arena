package edu.ieu.se360.wordhunt.reflection;

import edu.ieu.se360.wordhunt.model.PlayerScore;

/**
 * Extra Time power-up: Grants the player +30 seconds of personal extra time in the match.
 */
@PowerUpInfo(
        code = "EXTRA_TIME",
        name = "+30s Extra Time",
        description = "Grants the player 30 seconds of personal extra time to continue finding words.",
        multiplier = 30
)
public class ExtraTimePowerUp implements PowerUp {

    public ExtraTimePowerUp() {
    }

    @Override
    public String activate(PlayerScore playerScore) {
        if (playerScore != null) {
            playerScore.setExtraTimeUsed(true);
        }
        return "EXTRA_TIME_ACTIVATED";
    }

    /**
     * Extra Time does not multiply word scores; its annotation multiplier represents bonus seconds.
     */
    @Override
    public int applyScoreEffect(int currentScore) {
        return currentScore;
    }

    /**
     * Returns the number of extra seconds granted by this power-up (from {@link PowerUpInfo#multiplier()}).
     */
    public int getExtraSeconds() {
        PowerUpInfo info = this.getClass().getAnnotation(PowerUpInfo.class);
        return info != null ? info.multiplier() : 30;
    }
}
