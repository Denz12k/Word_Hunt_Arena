package edu.ieu.se360.wordhunt.engine;

import edu.ieu.se360.wordhunt.model.LetterTradeOffer;

import java.io.Serializable;

/**
 * Represents the outcome of a seller attempting to accept a {@link LetterTradeOffer}
 * in {@link GameSession#acceptTradeOffer(String, String)}.
 */
public class TradeAcceptResult implements Serializable {
    private static final long serialVersionUID = 1L;

    public enum Status {
        SUCCESS,
        OFFER_NOT_FOUND,
        OFFER_NOT_PENDING,
        SELF_TRADE_NOT_ALLOWED,
        INSUFFICIENT_LETTER,
        INVALID_PLAYER,
        MATCH_ENDED
    }

    private final Status status;
    private final LetterTradeOffer offer;
    private final String sellerUsername;
    private final String buyerUsername;
    private final char letter;
    private final int pointsAwarded;
    private final String message;

    public TradeAcceptResult(Status status,
                             LetterTradeOffer offer,
                             String sellerUsername,
                             String buyerUsername,
                             char letter,
                             int pointsAwarded,
                             String message) {
        this.status = status;
        this.offer = offer;
        this.sellerUsername = sellerUsername;
        this.buyerUsername = buyerUsername;
        this.letter = letter;
        this.pointsAwarded = pointsAwarded;
        this.message = message;
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }

    public Status getStatus() {
        return status;
    }

    public LetterTradeOffer getOffer() {
        return offer;
    }

    public String getSellerUsername() {
        return sellerUsername;
    }

    public String getBuyerUsername() {
        return buyerUsername;
    }

    public char getLetter() {
        return letter;
    }

    public int getPointsAwarded() {
        return pointsAwarded;
    }

    public String getMessage() {
        return message;
    }

    @Override
    public String toString() {
        return "TradeAcceptResult{" +
                "status=" + status +
                ", sellerUsername='" + sellerUsername + '\'' +
                ", buyerUsername='" + buyerUsername + '\'' +
                ", letter=" + letter +
                ", pointsAwarded=" + pointsAwarded +
                ", message='" + message + '\'' +
                '}';
    }
}
