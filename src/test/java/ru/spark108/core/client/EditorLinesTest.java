package ru.spark108.core.client;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

public class EditorLinesTest {
    @Test
    public void numbersLogicalLinesAndLeavesSoftWrapsBlank() {
        String text = "abcdef\n\nxyz\n";
        assertArrayEquals(new int[]{1, 0, 2, 3, 0, 4},
                EditorLines.numbers(text, Arrays.asList(0, 3, 7, 8, 10, 12)));
    }

    @Test
    public void numbersEmptyTextAndEveryEmptyLineIncludingTheLast() {
        assertArrayEquals(new int[]{1}, EditorLines.numbers("", Collections.singletonList(0)));
        assertArrayEquals(new int[]{1, 2, 3}, EditorLines.numbers("\n\n", Arrays.asList(0, 1, 2)));
    }
}
