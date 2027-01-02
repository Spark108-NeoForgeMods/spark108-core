package ru.spark108.core.client;

import java.util.List;

/** Logical line numbers are separate from wrapping, selection and the editable text. */
final class EditorLines {
    static final int BACKGROUND = 0xff12151a;
    static final int DIVIDER = 0xff363c45;
    static final int NUMBER = 0xff9099a6;
    static final int ACTIVE = 0xffffdc87;

    private EditorLines() {}

    static int gutterWidth(int digitWidth) {
        return digitWidth * 6 + 8;
    }

    static int[] numbers(String text, List<Integer> starts) {
        int[] numbers = new int[starts.size()];
        int logical = 0;
        for (int i = 0; i < starts.size(); i++) {
            int start = starts.get(i);
            if (start == 0 || text.charAt(start - 1) == '\n') {
                numbers[i] = ++logical;
            }
        }
        return numbers;
    }
}
