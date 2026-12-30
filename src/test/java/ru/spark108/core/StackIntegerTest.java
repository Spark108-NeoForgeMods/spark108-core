package ru.spark108.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

public class StackIntegerTest {
    @Test
    public void compactStringSwitchesAtTheUnsignedWordBoundary() {
        StackInteger value = new StackInteger();
        assertEquals("0", value.toCompactString());
        assertEquals("4294967295", value.set(0xffff_ffffL).toCompactString());
        assertEquals("-4294967295", value.negate().toCompactString());
        assertEquals("-4.29 × 10^9", value.decrement().toCompactString());
        assertEquals("4.29 × 10^9", value.abs().toCompactString());
        assertEquals("4294967296", value.toString());
        assertEquals("0", value.clear().toCompactString());
    }

    @Test
    public void compactStringHandlesRoundingAndLargeExponents() {
        StackInteger value = new StackInteger(9_994_000_000L);
        assertEquals("9.99 × 10^9", value.toCompactString());
        assertEquals("1.00 × 10^10", value.set(9_996_000_000L).toCompactString());
        assertEquals("-9.22 × 10^18", value.set(Long.MIN_VALUE).toCompactString());
        assertEquals("1.84 × 10^19", value.set(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE)).toCompactString());
        assertEquals("1.00 × 10^1200", value.set(BigInteger.TEN.pow(1200)).toCompactString());
    }

    @Test
    public void capacityIncludesUnusedWordsAndSurvivesClear() {
        StackInteger value = new StackInteger();
        assertEquals(2, value.capacity());
        assertEquals(0, value.limbCount());
        value.set(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE));
        assertEquals(2, value.limbCount());
        value.increment();
        assertEquals(3, value.limbCount());
        int allocated = value.capacity();
        assertTrue(allocated >= 3);
        value.decrement();
        assertEquals(2, value.limbCount());
        assertEquals(allocated, value.capacity());
        value.clear();
        assertEquals(0, value.limbCount());
        assertEquals(allocated, value.capacity());
        assertEquals(BigInteger.ONE, value.increment().toBigInteger());
    }

    @Test
    public void signedArithmeticMatchesBigInteger() {
        Random random = new Random(108);
        for (int i = 0; i < 300; i++) {
            BigInteger x = new BigInteger(random.nextInt(512), random);
            BigInteger y = new BigInteger(random.nextInt(512), random);
            if ((i & 1) != 0) x = x.negate();
            if ((i & 2) != 0) y = y.negate();
            StackInteger a = StackInteger.fromBigInteger(x);
            StackInteger b = new StackInteger(y);
            long delta = i % 4 == 0 ? Long.MIN_VALUE : random.nextLong();
            assertEquals(x, a.toBigInteger());
            assertEquals(x.signum(), a.signum());
            assertEquals((x.abs().bitLength() + 31) / 32, a.limbCount());
            assertEquals(x.compareTo(y), a.compareTo(b));
            assertEquals(x.add(y), a.copy().add(b).toBigInteger());
            assertEquals(x.subtract(y), a.copy().subtract(b).toBigInteger());
            assertEquals(x.add(BigInteger.valueOf(delta)), a.copy().add(delta).toBigInteger());
            assertEquals(x.subtract(BigInteger.valueOf(delta)), a.copy().subtract(delta).toBigInteger());
            assertEquals(x.multiply(y), a.copy().multiply(b).toBigInteger());
            if (y.signum() != 0) {
                assertEquals(x.divide(y), a.copy().divide(b).toBigInteger());
                assertEquals(x.remainder(y), a.copy().remainder(b).toBigInteger());
            }
            assertEquals(x, a.toBigInteger());
            assertEquals(y, b.toBigInteger());
        }
    }

    @Test
    public void sameOperandAndExceptionalOperationsPreserveInvariants() {
        StackInteger n = new StackInteger(Long.MIN_VALUE);
        assertSame(n, n.set(n));
        assertSame(n, n.add(n));
        assertEquals(BigInteger.ONE.shiftLeft(64).negate(), n.toBigInteger());
        assertEquals(n.hashCode(), n.copy().hashCode());
        assertEquals(BigInteger.ONE.shiftLeft(128), n.multiply(n).toBigInteger());
        assertEquals(BigInteger.ONE, n.divide(n).toBigInteger());
        assertTrue(n.remainder(n).isZero());
        assertTrue(n.set(-17).subtract(n).isZero());
        n.set(-9).abs().negate();
        assertThrows(ArithmeticException.class, () -> n.divide(new StackInteger()));
        assertThrows(ArithmeticException.class, () -> n.remainder(new StackInteger()));
        assertEquals(new StackInteger(-9), n);
        assertTrue(n.abs().trySubtract(n));
        assertTrue(n.isZero());
    }

    @Test
    public void conditionalDebitCannotOverdrawOrAcceptNegativeCosts() {
        StackInteger balance = new StackInteger(100);
        assertFalse(balance.trySubtract(101));
        assertFalse(balance.trySubtract(new StackInteger(BigInteger.ONE.shiftLeft(120))));
        assertThrows(IllegalArgumentException.class, () -> balance.trySubtract(Long.MIN_VALUE));
        assertThrows(IllegalArgumentException.class, () -> balance.trySubtract(new StackInteger(-1)));
        assertTrue(balance.trySubtract(100));
        assertTrue(balance.trySubtract(0));
        assertFalse(balance.trySubtract(1));
        assertTrue(balance.isZero());
    }

    @Test
    public void concurrentUpdatesAndDebitsKeepTheExactBalance() throws Exception {
        StackInteger unit = new StackInteger(BigInteger.ONE.shiftLeft(100));
        StackInteger balance = new StackInteger();
        Runnable credit = () -> {
            for (int i = 0; i < 2500; i++) {
                balance.add(unit).increment().add(2).decrement().subtract(2);
            }
        };
        runTogether(credit, credit, credit, credit);
        assertEquals(BigInteger.valueOf(10000).shiftLeft(100), balance.toBigInteger());
        AtomicInteger paid = new AtomicInteger();
        Runnable debit = () -> {
            while (balance.trySubtract(unit)) {
                paid.incrementAndGet();
            }
        };
        runTogether(debit, debit, debit, debit);
        assertEquals(10000, paid.get());
        assertTrue(balance.isZero());
    }

    @Test
    public void readersSeeCoherentSnapshotsDuringReplacement() throws Exception {
        BigInteger small = BigInteger.valueOf(-123);
        BigInteger large = BigInteger.ONE.shiftLeft(1024).subtract(BigInteger.ONE);
        StackInteger shared = new StackInteger(small);
        StackInteger other = new StackInteger(large);
        Runnable writer = () -> {
            for (int i = 0; i < 5000; i++) {
                shared.set(other).set(-123);
            }
        };
        Runnable reader = () -> {
            for (int i = 0; i < 5000; i++) {
                BigInteger snapshot = shared.copy().toBigInteger();
                assertTrue(small.equals(snapshot) || large.equals(snapshot));
                String compact = shared.toCompactString();
                assertTrue("-123".equals(compact) || "1.80 × 10^308".equals(compact));
            }
        };
        runTogether(writer, reader, reader);
    }

    @Test
    public void reversedOperandsDoNotDeadlock() throws Exception {
        StackInteger a = new StackInteger(1);
        StackInteger b = new StackInteger(1);
        runTogether(() -> usePair(a, b), () -> usePair(b, a));
        assertEquals(new StackInteger(1), a);
        assertEquals(a, b);
    }

    private static void usePair(StackInteger a, StackInteger b) {
        for (int i = 0; i < 2000; i++) {
            a.set(b).multiply(b).divide(b);
            assertEquals(0, a.compareTo(b));
            assertEquals(a, b);
        }
    }

    private static void runTogether(Runnable... actions) throws Exception {
        CountDownLatch ready = new CountDownLatch(actions.length);
        ExecutorService workers = Executors.newFixedThreadPool(actions.length, task -> {
            Thread thread = new Thread(task, "StackIntegerTest");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Runnable action : actions) {
                futures.add(workers.submit(() -> {
                    ready.countDown();
                    ready.await();
                    action.run();
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    public void configurationKeepsDecimalSnapshotsBeyondLongRange() {
        BigInteger initial = BigInteger.ONE.shiftLeft(4096);
        StackInteger limit = new StackInteger(initial);
        ConfigurationSection section = new ConfigurationSection("storage").add("capacity", limit);
        limit.clear();
        assertEquals(initial.toString(), section.get("capacity").getAsString());
        StackInteger loaded = section.get("capacity", StackInteger.class);
        assertEquals(initial, loaded.toBigInteger());
        loaded.increment();
        assertEquals(initial, section.get("capacity", StackInteger.class).toBigInteger());
    }

    @Test
    public void configurationReloadsLargeValuesAndRejectsFractionalEdits() throws IOException {
        Path directory = Files.createTempDirectory("stack-integer");
        Path path = directory.resolve("storage.json5");
        try {
            ConfigurationSection section = new ConfigurationSection("storage").add("capacity", new StackInteger());
            section.register(path);
            BigInteger capacity = BigInteger.TEN.pow(1200).add(BigInteger.ONE);
            section.set("capacity", capacity.toString());
            assertTrue(ConfigurationJson.read(path).getAsJsonPrimitive("capacity").isString());
            assertThrows(IllegalArgumentException.class, () -> section.set("capacity", "12.5"));
            section.reload();
            assertEquals(capacity, section.get("capacity", StackInteger.class).toBigInteger());
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(directory);
        }
    }
}
