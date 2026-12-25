package dev.fraud.decision;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** A payment as it arrives, before anyone knows whether it is fraud. Money is in cents. */
public record Payment(String paymentId, Long eventTime, Type type, Long amountCents, String origAccount,
                      String destAccount, Long origBalanceCents, Long destBalanceCents) {

    public enum Type { PAYMENT, TRANSFER, CASH_OUT, CASH_IN, DEBIT }

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final long MAX_CENTS = 1_000_000_000_000_00L;
    private static final long MAX_TIME = 4_102_444_800_000L; // year 2100

    /** Throws if the message can never be decided, however often it is retried. */
    public Payment validated() {
        id("paymentId", paymentId);
        id("origAccount", origAccount);
        id("destAccount", destAccount);
        if (type == null) throw new IllegalArgumentException("type is missing");
        range("eventTime", eventTime, MAX_TIME);
        range("amountCents", amountCents, MAX_CENTS);
        range("origBalanceCents", origBalanceCents, MAX_CENTS);
        range("destBalanceCents", destBalanceCents, MAX_CENTS);
        return this;
    }

    private static void id(String field, String v) {
        if (v == null || !ID.matcher(v).matches()) throw new IllegalArgumentException(field + " is missing or malformed");
    }

    private static void range(String field, Long v, long max) {
        if (v == null || v < 0 || v > max) throw new IllegalArgumentException(field + " is missing or out of range");
    }

    boolean outgoing() {
        return type == Type.TRANSFER || type == Type.CASH_OUT;
    }

    /** Identifies the contents, so a reused ID with a changed amount is not taken for a retry. */
    String hash() {
        String all = String.join("|", paymentId, eventTime.toString(), type.name(), amountCents.toString(),
                origAccount, destAccount, origBalanceCents.toString(), destBalanceCents.toString());
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(all.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
