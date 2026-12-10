package edu.ieu.se360.wordhunt.model;

import java.io.Serializable;
import java.util.Collections;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Represents a live letter trade offer created by a player (buyer) during an active match.
 * Another player (seller) who owns the requested letter may accept the offer to transfer
 * one copy of that letter to the buyer in exchange for bonus points.
 */
public class LetterTradeOffer implements Serializable {
    private static final long serialVersionUID = 1L;

    public enum Status {
        PENDING,
        ACCEPTED,
        EXPIRED
    }

    private String offerId;
    private String buyerUsername;
    private char requestedLetter;
    private int offeredPoints;
    private long createdAtMillis;
    private volatile Status status;
    private volatile String acceptedByUsername;
    private final Set<String> ignoredByUsers;

    public LetterTradeOffer() {
        this.status = Status.PENDING;
        this.createdAtMillis = System.currentTimeMillis();
        this.ignoredByUsers = ConcurrentHashMap.newKeySet();
    }

    public LetterTradeOffer(String offerId, String buyerUsername, char requestedLetter, int offeredPoints) {
        this(offerId, buyerUsername, requestedLetter, offeredPoints, System.currentTimeMillis());
    }

    public LetterTradeOffer(String offerId, String buyerUsername, char requestedLetter, int offeredPoints, long createdAtMillis) {
        this.offerId = offerId;
        this.buyerUsername = buyerUsername;
        this.requestedLetter = Character.toUpperCase(requestedLetter);
        this.offeredPoints = offeredPoints;
        this.createdAtMillis = createdAtMillis;
        this.status = Status.PENDING;
        this.acceptedByUsername = null;
        this.ignoredByUsers = ConcurrentHashMap.newKeySet();
    }

    public String getOfferId() {
        return offerId;
    }

    public void setOfferId(String offerId) {
        this.offerId = offerId;
    }

    public String getBuyerUsername() {
        return buyerUsername;
    }

    public void setBuyerUsername(String buyerUsername) {
        this.buyerUsername = buyerUsername;
    }

    public char getRequestedLetter() {
        return requestedLetter;
    }

    public void setRequestedLetter(char requestedLetter) {
        this.requestedLetter = Character.toUpperCase(requestedLetter);
    }

    public int getOfferedPoints() {
        return offeredPoints;
    }

    public void setOfferedPoints(int offeredPoints) {
        this.offeredPoints = offeredPoints;
    }

    public long getCreatedAtMillis() {
        return createdAtMillis;
    }

    public void setCreatedAtMillis(long createdAtMillis) {
        this.createdAtMillis = createdAtMillis;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }

    public boolean isPending() {
        return status == Status.PENDING;
    }

    public boolean isAccepted() {
        return status == Status.ACCEPTED;
    }

    public boolean isExpired() {
        return status == Status.EXPIRED;
    }

    public String getAcceptedByUsername() {
        return acceptedByUsername;
    }

    public void setAcceptedByUsername(String acceptedByUsername) {
        this.acceptedByUsername = acceptedByUsername;
    }

    public boolean isBuyer(String username) {
        if (buyerUsername == null || username == null || username.isBlank()) {
            return false;
        }
        return buyerUsername.trim().equalsIgnoreCase(username.trim());
    }

    public Set<String> getIgnoredByUsers() {
        return Collections.unmodifiableSet(ignoredByUsers);
    }

    public boolean addIgnoredByUser(String username) {
        if (username == null || username.isBlank()) {
            return false;
        }
        return ignoredByUsers.add(username.trim().toLowerCase(Locale.ENGLISH));
    }

    public boolean isIgnoredBy(String username) {
        if (username == null || username.isBlank()) {
            return false;
        }
        return ignoredByUsers.contains(username.trim().toLowerCase(Locale.ENGLISH));
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        LetterTradeOffer that = (LetterTradeOffer) o;
        return Objects.equals(offerId, that.offerId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(offerId);
    }

    @Override
    public String toString() {
        return "LetterTradeOffer{" +
                "offerId='" + offerId + '\'' +
                ", buyerUsername='" + buyerUsername + '\'' +
                ", requestedLetter=" + requestedLetter +
                ", offeredPoints=" + offeredPoints +
                ", createdAtMillis=" + createdAtMillis +
                ", status=" + status +
                ", acceptedByUsername='" + acceptedByUsername + '\'' +
                ", ignoredByUsers=" + ignoredByUsers +
                '}';
    }
}
