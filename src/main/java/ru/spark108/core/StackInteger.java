package ru.spark108.core;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

/**
 * Mutable, thread-safe arbitrary-precision signed integer.
 *
 * The magnitude is stored as little-endian 32-bit limbs in an int[].
 * Addition, subtraction and +/-1 operate directly on those limbs.
 * Multiplication, division and remainder delegate to java.math.BigInteger.
 *
 * <p>Each operation is atomic, including operations on two instances. A chain of
 * method calls is not a transaction. Use {@link #trySubtract(long)} for a conditional
 * debit and {@link #toBigInteger()} for an immutable snapshot. The value and hash
 * code change together, so do not mutate a number while using it as a map key.
 */
public final class StackInteger implements Comparable<StackInteger> {
    private static final long MASK = 0xFFFF_FFFFL;
    private static final long BASE = 1L << 32;

    // A stable order prevents opposite operations (a.add(b), b.add(a)) from deadlocking.
    private static final AtomicLong NEXT_ORDER = new AtomicLong();
    private final transient long lockOrder = NEXT_ORDER.getAndIncrement();

    private int[] limbs = new int[2];
    private int used;        // 0 for zero; otherwise count of used limbs
    private int sign;        // -1, 0, or +1

    public StackInteger() {
    }

    public StackInteger(long value) {
        set(value);
    }

    public StackInteger(BigInteger value) {
        set(value);
    }

    public static StackInteger fromBigInteger(BigInteger value) {
        return new StackInteger(value);
    }

    public synchronized StackInteger set(long value) {
        if (value == 0) {
            return clear();
        }
        // For Long.MIN_VALUE, -value has the correct unsigned magnitude bits.
        long magnitudeBits = value < 0 ? -value : value;
        return setMagnitude(magnitudeBits, value < 0 ? -1 : 1);
    }

    public synchronized StackInteger set(BigInteger value) {
        Objects.requireNonNull(value, "value");
        if (value.signum() == 0) {
            return clear();
        }

        BigInteger magnitude = value.abs();
        byte[] bytes = magnitude.toByteArray();
        int count = ((magnitude.bitLength() - 1) / 32) + 1;
        ensureCapacity(count);
        Arrays.fill(limbs, 0, count, 0);

        for (int i = 0; i < bytes.length && (i >>> 2) < count; i++) {
            limbs[i >>> 2] |= (bytes[bytes.length - 1 - i] & 0xFF) << ((i & 3) * 8);
        }
        used = count;
        sign = value.signum();
        return this;
    }

    public StackInteger set(StackInteger other) {
        return withBoth(other, StackInteger::copyFrom);
    }

    private StackInteger copyFrom(StackInteger other) {
        if (other == this) {
            return this;
        }
        ensureCapacity(other.used);
        System.arraycopy(other.limbs, 0, limbs, 0, other.used);
        used = other.used;
        sign = other.sign;
        return this;
    }

    public synchronized BigInteger toBigInteger() {
        if (sign == 0) {
            return BigInteger.ZERO;
        }
        byte[] magnitude = new byte[used * 4];
        for (int i = 0; i < used; i++) {
            int word = limbs[i];
            int p = magnitude.length - (i + 1) * 4;
            magnitude[p] = (byte) (word >>> 24);
            magnitude[p + 1] = (byte) (word >>> 16);
            magnitude[p + 2] = (byte) (word >>> 8);
            magnitude[p + 3] = (byte) word;
        }
        return new BigInteger(sign, magnitude);
    }

    public StackInteger add(StackInteger other) {
        return withBoth(other, (a, b) -> a.addSigned(b, b.sign));
    }

    public StackInteger subtract(StackInteger other) {
        return withBoth(other, (a, b) -> a.addSigned(b, -b.sign));
    }

    public synchronized StackInteger add(long value) {
        return addSignedLong(value, false);
    }

    public synchronized StackInteger subtract(long value) {
        return addSignedLong(value, true);
    }

    /**
     * Atomically subtracts a non-negative amount if the balance covers it.
     * Returns false without changing the balance if it is insufficient.
     * @throws IllegalArgumentException if the amount is negative
     */
    public synchronized boolean trySubtract(long amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("Amount must be non-negative.");
        }
        if (sign < 0 || (amount > 0 && compareMagnitude(amount) < 0)) {
            return false;
        }
        if (amount > 0) {
            subtractMagnitude(amount);
        }
        return true;
    }

    /** Same as {@link #trySubtract(long)} for an arbitrary-precision amount. */
    public boolean trySubtract(StackInteger amount) {
        return withBoth(amount, (balance, cost) -> {
            if (cost.sign < 0) {
                throw new IllegalArgumentException("Amount must be non-negative.");
            }
            if (balance.sign < 0 || balance.compareMagnitude(cost) < 0) {
                return false;
            }
            balance.subtractMagnitude(cost);
            return true;
        });
    }

    public synchronized StackInteger increment() {
        if (sign == 0) {
            return set(1);
        }
        if (sign > 0) {
            incrementMagnitude();
        } else {
            decrementMagnitude();
        }
        return this;
    }

    public synchronized StackInteger decrement() {
        if (sign == 0) {
            return set(-1);
        }
        if (sign > 0) {
            decrementMagnitude();
        } else {
            incrementMagnitude();
        }
        return this;
    }

    /** In-place multiplication using BigInteger internally. */
    public StackInteger multiply(StackInteger other) {
        return withBoth(other, (a, b) -> a.set(a.toBigInteger().multiply(b.toBigInteger())));
    }

    /** In-place division truncated toward zero, like BigInteger.divide. */
    public StackInteger divide(StackInteger other) {
        return withBoth(other, (a, b) -> a.set(a.toBigInteger().divide(b.toBigInteger())));
    }

    /** In-place remainder; the sign follows the dividend. */
    public StackInteger remainder(StackInteger other) {
        return withBoth(other, (a, b) -> a.set(a.toBigInteger().remainder(b.toBigInteger())));
    }

    public synchronized StackInteger negate() {
        sign = -sign;
        return this;
    }

    public synchronized StackInteger abs() {
        if (sign < 0) {
            sign = 1;
        }
        return this;
    }

    public synchronized StackInteger clear() {
        used = 0;
        sign = 0;
        return this;
    }

    public synchronized boolean isZero() {
        return sign == 0;
    }

    public synchronized int signum() {
        return sign;
    }

    /** How many 32-bit limbs are currently used (zero uses 0). */
    public synchronized int limbCount() {
        return used;
    }

    /** Number of allocated 32-bit limbs, including spare capacity retained after clear(). */
    public synchronized int capacity() {
        return limbs.length;
    }

    public synchronized StackInteger copy() {
        return new StackInteger().copyFrom(this);
    }

    @Override
    public int compareTo(StackInteger other) {
        return withBoth(other, StackInteger::compareSigned);
    }

    private int compareSigned(StackInteger other) {
        if (sign != other.sign) {
            return Integer.compare(sign, other.sign);
        }
        if (sign == 0) {
            return 0;
        }
        int cmp = compareMagnitude(other);
        return sign > 0 ? cmp : -cmp;
    }

    @Override
    public boolean equals(Object obj) {
        return this == obj || (obj instanceof StackInteger && compareTo((StackInteger) obj) == 0);
    }

    @Override
    public synchronized int hashCode() {
        int hash = sign;
        for (int i = 0; i < used; i++) {
            hash = 31 * hash + limbs[i];
        }
        return hash;
    }

    @Override
    public String toString() {
        return toBigInteger().toString();
    }

    /** Exact for a single 32-bit limb, otherwise approximate with two decimal places. */
    public String toCompactString() {
        int count;
        int valueSign;
        long high;
        long next;
        // Snapshot only the leading words so formatting does not block updates.
        synchronized (this) {
            if (sign == 0) {
                return "0";
            }
            count = used;
            valueSign = sign;
            high = Integer.toUnsignedLong(limbs[count - 1]);
            next = count > 1 ? Integer.toUnsignedLong(limbs[count - 2]) : 0;
        }

        String prefix = valueSign < 0 ? "-" : "";
        if (count == 1) {
            return prefix + high;
        }

        double value = high + next / (double) BASE;
        double log10 = Math.log10(value) + (count - 1) * 32.0 * Math.log10(2.0);
        long exponent = (long) Math.floor(log10);
        double mantissa = Math.pow(10.0, log10 - exponent);
        mantissa = Math.round(mantissa * 100.0) / 100.0;
        if (mantissa >= 10.0) {
            mantissa /= 10.0;
            exponent++;
        }
        return String.format(Locale.ROOT, "%s%.2f × 10^%d", prefix, mantissa, exponent);
    }

    // Do not acquire either monitor before entering this method. When both operands
    // are the same instance, the second synchronized block reenters its monitor.
    private <T> T withBoth(StackInteger other, BiFunction<StackInteger, StackInteger, T> operation) {
        Objects.requireNonNull(other, "other");
        StackInteger first = lockOrder < other.lockOrder ? this : other;
        StackInteger second = first == this ? other : this;
        synchronized (first) {
            synchronized (second) {
                return operation.apply(this, other);
            }
        }
    }

    private StackInteger addSigned(StackInteger other, int otherSign) {
        if (otherSign == 0) {
            return this;
        }
        if (sign == 0) {
            copyFrom(other);
            sign = otherSign;
            return this;
        }
        if (sign == otherSign) {
            addMagnitude(other);
            return this;
        }

        int cmp = compareMagnitude(other);
        if (cmp == 0) {
            return clear();
        }
        if (cmp > 0) {
            subtractMagnitude(other);
        } else {
            subtractOtherMagnitudeFromThis(other);
            sign = otherSign;
        }
        return this;
    }

    private StackInteger addSignedLong(long value, boolean negateValue) {
        if (value == 0) {
            return this;
        }
        int valueSign = value < 0 ? -1 : 1;
        if (negateValue) {
            valueSign = -valueSign;
        }
        // The bits represent an unsigned magnitude even for Long.MIN_VALUE.
        long magnitude = value < 0 ? -value : value;

        if (sign == 0) {
            return setMagnitude(magnitude, valueSign);
        }
        if (sign == valueSign) {
            addMagnitude(magnitude);
            return this;
        }

        int cmp = compareMagnitude(magnitude);
        if (cmp == 0) {
            return clear();
        }
        if (cmp > 0) {
            subtractMagnitude(magnitude);
        } else {
            subtractLongMagnitudeFromThis(magnitude);
            sign = valueSign;
        }
        return this;
    }

    private StackInteger setMagnitude(long magnitude, int newSign) {
        ensureCapacity(2);
        limbs[0] = (int) magnitude;
        int high = (int) (magnitude >>> 32);
        used = high == 0 ? 1 : 2;
        if (high != 0) {
            limbs[1] = high;
        }
        sign = newSign;
        return this;
    }

    private void addMagnitude(StackInteger other) {
        int count = Math.max(used, other.used);
        ensureCapacity(count + 1);
        long carry = 0;
        for (int i = 0; i < count; i++) {
            long left = i < used ? (limbs[i] & MASK) : 0;
            long right = i < other.used ? (other.limbs[i] & MASK) : 0;
            long sum = left + right + carry;
            limbs[i] = (int) sum;
            carry = sum >>> 32;
        }
        used = count;
        if (carry != 0) {
            limbs[used++] = (int) carry;
        }
    }

    private void subtractMagnitude(StackInteger other) {
        long borrow = 0;
        for (int i = 0; i < used; i++) {
            long left = limbs[i] & MASK;
            long right = (i < other.used ? (other.limbs[i] & MASK) : 0) + borrow;
            long diff = left - right;
            if (diff < 0) {
                diff += BASE;
                borrow = 1;
            } else {
                borrow = 0;
            }
            limbs[i] = (int) diff;
        }
        normalize();
    }

    /** Calculates |other| - |this| when |other| > |this|. */
    private void subtractOtherMagnitudeFromThis(StackInteger other) {
        ensureCapacity(other.used);
        long borrow = 0;
        for (int i = 0; i < other.used; i++) {
            long left = other.limbs[i] & MASK;
            long right = (i < used ? (limbs[i] & MASK) : 0) + borrow;
            long diff = left - right;
            if (diff < 0) {
                diff += BASE;
                borrow = 1;
            } else {
                borrow = 0;
            }
            limbs[i] = (int) diff;
        }
        used = other.used;
        normalize();
    }

    private void addMagnitude(long magnitude) {
        long low = magnitude & MASK;
        long high = (magnitude >>> 32) & MASK;
        int count = Math.max(used, high != 0 ? 2 : 1);
        ensureCapacity(count + 1);
        long carry = 0;
        for (int i = 0; i < count; i++) {
            long left = i < used ? (limbs[i] & MASK) : 0;
            long right = i == 0 ? low : (i == 1 ? high : 0);
            long sum = left + right + carry;
            limbs[i] = (int) sum;
            carry = sum >>> 32;
        }
        used = count;
        if (carry != 0) {
            limbs[used++] = (int) carry;
        }
    }

    private void subtractMagnitude(long magnitude) {
        long low = magnitude & MASK;
        long high = (magnitude >>> 32) & MASK;
        long borrow = 0;
        for (int i = 0; i < used; i++) {
            long right = (i == 0 ? low : (i == 1 ? high : 0)) + borrow;
            long diff = (limbs[i] & MASK) - right;
            if (diff < 0) {
                diff += BASE;
                borrow = 1;
            } else {
                borrow = 0;
            }
            limbs[i] = (int) diff;
        }
        normalize();
    }

    /** Calculates unsigned long magnitude - |this| when magnitude > |this|. */
    private void subtractLongMagnitudeFromThis(long magnitude) {
        long low = magnitude & MASK;
        long high = (magnitude >>> 32) & MASK;
        int count = high != 0 ? 2 : 1;
        ensureCapacity(count);
        long borrow = 0;
        for (int i = 0; i < count; i++) {
            long left = i == 0 ? low : high;
            long right = (i < used ? (limbs[i] & MASK) : 0) + borrow;
            long diff = left - right;
            if (diff < 0) {
                diff += BASE;
                borrow = 1;
            } else {
                borrow = 0;
            }
            limbs[i] = (int) diff;
        }
        used = count;
        normalize();
    }

    private int compareMagnitude(StackInteger other) {
        if (used != other.used) {
            return Integer.compare(used, other.used);
        }
        for (int i = used - 1; i >= 0; i--) {
            int cmp = Integer.compareUnsigned(limbs[i], other.limbs[i]);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    private int compareMagnitude(long magnitude) {
        int count = (magnitude >>> 32) != 0 ? 2 : 1;
        if (used != count) {
            return Integer.compare(used, count);
        }
        for (int i = used - 1; i >= 0; i--) {
            long word = i == 0 ? (magnitude & MASK) : ((magnitude >>> 32) & MASK);
            int cmp = Long.compare(limbs[i] & MASK, word);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    private void incrementMagnitude() {
        for (int i = 0; i < used; i++) {
            if (limbs[i] != -1) {
                limbs[i]++;
                return;
            }
            limbs[i] = 0;
        }
        ensureCapacity(used + 1);
        limbs[used++] = 1;
    }

    private void decrementMagnitude() {
        int i = 0;
        while (limbs[i] == 0) {
            limbs[i] = -1;
            i++;
        }
        limbs[i]--;
        normalize();
    }

    private void normalize() {
        while (used > 0 && limbs[used - 1] == 0) {
            used--;
        }
        if (used == 0) {
            sign = 0;
        }
    }

    private void ensureCapacity(int capacity) {
        if (capacity <= limbs.length) {
            return;
        }
        int newLength = limbs.length;
        while (newLength < capacity) {
            if (newLength > Integer.MAX_VALUE / 2) {
                newLength = capacity;
                break;
            }
            newLength *= 2;
        }
        limbs = Arrays.copyOf(limbs, newLength);
    }
}
